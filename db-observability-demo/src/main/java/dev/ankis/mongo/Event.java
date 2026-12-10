package dev.ankis.mongo;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("events")
public record Event(@Id String id, String type, Instant at) {

    public static Event of(String type) {
        return new Event(null, type, Instant.now());
    }
}
