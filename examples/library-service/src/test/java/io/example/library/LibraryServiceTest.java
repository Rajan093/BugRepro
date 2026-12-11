package io.example.library;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 3, 2);

    private RecordingNotifier notifier;
    private LibraryService library;

    @BeforeEach
    void setUp() {
        notifier = new RecordingNotifier();
        library = new LibraryService(notifier, new FineCalculator(25));
        library.addBook(new Book("b1", "Dune", "Frank Herbert"));
        library.addBook(new Book("b2", "Emma", "Jane Austen"));
        library.addMember(new Member("m1", "Asha", "asha@example.com"));
        library.addMember(new Member("m2", "Ben", "ben@example.com"));
    }

    @Test
    void borrowSetsDueDateTwoWeeksLater() {
        Loan loan = library.borrow("m1", "b1", DAY);
        assertEquals(DAY.plusDays(14), loan.getDueDate());
        assertFalse(loan.getBook().isAvailable());
    }

    @Test
    void cannotBorrowABookThatIsOut() {
        library.borrow("m1", "b1", DAY);
        assertThrows(IllegalStateException.class, () -> library.borrow("m2", "b1", DAY));
    }

    @Test
    void returnedBookBecomesAvailable() {
        Loan loan = library.borrow("m1", "b1", DAY);
        library.returnBook(loan.getId(), DAY.plusDays(3));
        assertTrue(loan.getBook().isAvailable());
    }
}
