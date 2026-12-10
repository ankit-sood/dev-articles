package dev.ankis;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** Case B, done right: our own MongoClient plus the two Micrometer listeners. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"demo.mongo.custom-client=true", "demo.mongo.listeners=true"})
class MongoCustomClientWithListenersTest extends MongoMetricsTestBase {

    @Test
    void metricsAppearBecauseWeRegisteredTheListeners() {
        doSomeMongoWork();

        assertThat(registry.find("mongodb.driver.commands").tag("command", "insert").timer().count())
                .isEqualTo(1);
        assertThat(registry.find("mongodb.driver.pool.size").gauge()).isNotNull();
    }
}
