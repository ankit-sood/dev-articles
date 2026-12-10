package dev.ankis.postgres;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/postgres")
class PostgresController {

    private final AuthorQueries queries;
    private final JdbcTemplate jdbc;

    PostgresController(AuthorQueries queries, JdbcTemplate jdbc) {
        this.queries = queries;
        this.jdbc = jdbc;
    }

    @GetMapping("/authors/n-plus-one")
    Map<String, Integer> nPlusOne() {
        return Map.of("books", queries.countBooksNPlusOne());
    }

    @GetMapping("/authors/join-fetch")
    Map<String, Integer> joinFetch() {
        return Map.of("books", queries.countBooksJoinFetch());
    }

    /** Holds one pooled connection for {@code ms} milliseconds. Fire several in parallel to exhaust the pool. */
    @GetMapping("/pool/hold")
    Map<String, Object> hold(@RequestParam(defaultValue = "1500") long ms) {
        jdbc.queryForObject("select pg_sleep(?) is not null", Boolean.class, ms / 1000.0);
        return Map.of("heldMs", ms);
    }
}
