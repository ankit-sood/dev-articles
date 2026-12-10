package dev.ankis;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;

/** Shared plumbing: subclasses only decide how the Mongo client gets built. */
abstract class MongoMetricsTestBase {

    @Autowired
    TestRestTemplate http;
    @Autowired
    MeterRegistry registry;

    void doSomeMongoWork() {
        http.postForObject("/api/mongo/events?type=click", null, String.class);
        http.getForObject("/api/mongo/events?type=click", String.class);
    }

    long mongoMeterCount() {
        return registry.getMeters().stream()
                .filter(m -> m.getId().getName().startsWith("mongodb."))
                .count();
    }

    String mongoMeterNames() {
        return registry.getMeters().stream()
                .map(m -> m.getId().getName())
                .filter(n -> n.startsWith("mongodb."))
                .distinct().sorted().collect(Collectors.joining(", "));
    }
}
