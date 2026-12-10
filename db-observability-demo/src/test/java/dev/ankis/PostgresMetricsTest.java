package dev.ankis;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PostgresMetricsTest {

    private static final String PG = "/api/postgres";

    @Autowired
    TestRestTemplate http;
    @Autowired
    MeterRegistry registry;

    @Test
    void hikariPoolMetricsExistWithZeroCode() {
        assertThat(registry.find("hikaricp.connections.max").tag("pool", "demo-pool").gauge().value())
                .isEqualTo(5);
    }

    @Test
    void jdbcQueryTimerIsRecordedPerStatementWithLowCardinalityTags() {
        http.getForObject(PG + "/authors/join-fetch", String.class);

        var timer = registry.find("jdbc.query").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isPositive();
        // Tags are driver/datasource/pool/error: never the SQL text.
        assertThat(timer.getId().getTags()).extracting(t -> t.getKey())
                .doesNotContain("sql", "query");
    }

    @Test
    void repositoryInvocationsAreTimedByMethod() {
        http.getForObject(PG + "/authors/join-fetch", String.class);

        assertThat(registry.find("spring.data.repository.invocations")
                .tag("repository", "AuthorRepository").tag("method", "findAllWithBooks").timer())
                .isNotNull();
    }

    /** query.executions is 1 either way: only collections.fetches and statements expose the N+1. */
    @Test
    void collectionFetchesRevealNPlusOneThatQueryExecutionsCannot() {
        double fetchesBefore = hibernate("hibernate.collections.fetches");
        double statementsBefore = hibernate("hibernate.statements", "status", "prepared");
        double executionsBefore = hibernate("hibernate.query.executions");

        http.getForObject(PG + "/authors/n-plus-one", String.class);

        assertThat(hibernate("hibernate.collections.fetches") - fetchesBefore).isEqualTo(50);
        assertThat(hibernate("hibernate.statements", "status", "prepared") - statementsBefore).isEqualTo(51);
        assertThat(hibernate("hibernate.query.executions") - executionsBefore).isEqualTo(1);

        fetchesBefore = hibernate("hibernate.collections.fetches");
        statementsBefore = hibernate("hibernate.statements", "status", "prepared");
        executionsBefore = hibernate("hibernate.query.executions");

        http.getForObject(PG + "/authors/join-fetch", String.class);

        assertThat(hibernate("hibernate.collections.fetches") - fetchesBefore).isZero();
        assertThat(hibernate("hibernate.statements", "status", "prepared") - statementsBefore).isEqualTo(1);
        assertThat(hibernate("hibernate.query.executions") - executionsBefore).isEqualTo(1);
    }

    @Test
    void poolExhaustionShowsUpAsTimeoutsAndPendingThreads() {
        double timeoutsBefore = registry.get("hikaricp.connections.timeout").counter().count();
        ExecutorService callers = Executors.newFixedThreadPool(8);
        try {
            var calls = IntStream.range(0, 8)
                    .mapToObj(i -> CompletableFuture.supplyAsync(
                            () -> http.getForEntity(PG + "/pool/hold?ms=3000", String.class)
                                    .getStatusCode().value(), callers))
                    .toList();
            long failed = calls.stream().map(CompletableFuture::join).filter(code -> code == 500).count();

            assertThat(failed).isEqualTo(3); // pool of 5, 8 callers, 2s connection-timeout
            double timeoutsAfter = registry.get("hikaricp.connections.timeout").counter().count();
            assertThat(timeoutsAfter - timeoutsBefore).isEqualTo(3);
        } finally {
            callers.shutdown();
        }
    }

    private double hibernate(String name, String... tags) {
        return registry.get(name).tags(tags).functionCounter().count();
    }
}
