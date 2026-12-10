package dev.ankis.postgres;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The same answer computed two ways: one SELECT per author, or one JOIN. */
@Service
@Transactional(readOnly = true)
class AuthorQueries {

    private final AuthorRepository authors;

    AuthorQueries(AuthorRepository authors) {
        this.authors = authors;
    }

    /** 1 query for authors + 1 per author for its books = 51 statements. */
    int countBooksNPlusOne() {
        return countBooks(authors.findAll());
    }

    /** One statement. */
    int countBooksJoinFetch() {
        return countBooks(authors.findAllWithBooks());
    }

    private int countBooks(List<Author> list) {
        return list.stream().mapToInt(a -> a.getBooks().size()).sum();
    }
}
