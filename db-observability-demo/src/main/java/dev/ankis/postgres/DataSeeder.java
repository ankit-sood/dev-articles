package dev.ankis.postgres;

import java.util.stream.IntStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Seeds 50 authors x 3 books so the N+1 demo has something to chew on. */
@Component
class DataSeeder implements CommandLineRunner {

    static final int AUTHORS = 50;
    static final int BOOKS_PER_AUTHOR = 3;

    private final AuthorRepository authors;
    private final boolean enabled;

    DataSeeder(AuthorRepository authors, @Value("${demo.seed.enabled:true}") boolean enabled) {
        this.authors = authors;
        this.enabled = enabled;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (!enabled || authors.count() > 0) {
            return;
        }
        IntStream.rangeClosed(1, AUTHORS).forEach(this::seedAuthor);
    }

    private void seedAuthor(int n) {
        Author author = new Author("author-" + n);
        IntStream.rangeClosed(1, BOOKS_PER_AUTHOR)
                .forEach(b -> author.getBooks().add(new Book("book-" + n + "-" + b, author)));
        authors.save(author);
    }
}
