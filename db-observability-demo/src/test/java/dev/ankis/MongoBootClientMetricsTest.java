package dev.ankis;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** Case A: Spring Boot builds the MongoClient, so the metrics listeners come for free. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MongoBootClientMetricsTest extends MongoMetricsTestBase {

    @Test
    void commandAndPoolMetricsAppearWithoutAnyCode() {
        doSomeMongoWork();

        assertThat(registry.find("mongodb.driver.commands").tag("command", "insert").tag("collection", "events")
                .tag("status", "SUCCESS").timer().count()).isEqualTo(1);
        assertThat(registry.find("mongodb.driver.commands").tag("command", "find").timer().count())
                .isEqualTo(1);
        assertThat(registry.find("mongodb.driver.pool.size").gauge()).isNotNull();
    }

    @Test
    void failedCommandsAreTaggedFailed() {
        http.getForObject("/api/mongo/fail", String.class);

        assertThat(registry.find("mongodb.driver.commands").tag("status", "FAILED").timer().count())
                .isEqualTo(1);
    }
}
