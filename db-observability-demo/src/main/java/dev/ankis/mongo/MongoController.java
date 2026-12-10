package dev.ankis.mongo;

import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/mongo")
class MongoController {

    private final EventRepository events;
    private final MongoTemplate mongo;

    MongoController(EventRepository events, MongoTemplate mongo) {
        this.events = events;
        this.mongo = mongo;
    }

    @PostMapping("/events")
    Event insert(@RequestParam(defaultValue = "click") String type) {
        return events.save(Event.of(type));
    }

    @GetMapping("/events")
    List<Event> find(@RequestParam(defaultValue = "click") String type) {
        return events.findByType(type);
    }

    /** Sends a command the server rejects, so we can see what a failed command looks like in the metrics. */
    @GetMapping("/fail")
    Map<String, String> fail() {
        try {
            mongo.executeCommand(new Document("thisCommandDoesNotExist", 1));
            return Map.of("result", "unexpectedly succeeded");
        } catch (RuntimeException e) {
            return Map.of("result", "failed as intended", "error", e.getClass().getSimpleName());
        }
    }
}
