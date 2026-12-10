package dev.ankis;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** Case B, the trap: our own MongoClient, no listeners. The app works fine and is completely blind. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"demo.mongo.custom-client=true", "demo.mongo.listeners=false"})
class MongoCustomClientWithoutListenersTest extends MongoMetricsTestBase {

    @Test
    void appWorksButThereAreZeroMongoMetrics() {
        doSomeMongoWork(); // would throw if the app were broken

        assertThat(mongoMeterCount()).as("mongo meters: %s", mongoMeterNames()).isZero();
    }
}
