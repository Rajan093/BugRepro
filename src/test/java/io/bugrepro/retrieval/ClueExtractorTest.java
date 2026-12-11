package io.bugrepro.retrieval;

import io.bugrepro.TestFixtures;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClueExtractorTest {

    @Test
    void readsStackFramesAndExceptionTypes() {
        Clues c = ClueExtractor.extract("crash", TestFixtures.issue("03-fine-crash-for-unreturned-loan"));
        assertThat(c.frames()).first().isEqualTo("io.example.library.FineCalculator#daysLate:22");
        assertThat(c.exceptionTypes()).containsExactly("NullPointerException");
    }

    @Test
    void readsCodeNamesFromProse() {
        Clues c = ClueExtractor.extract("title", TestFixtures.issue("02-reservation-not-notified"));
        assertThat(c.codeNames()).contains("LibraryService.returnBook", "ReservationQueue", "notifyMember");
        assertThat(c.exceptionTypes()).isEmpty();
    }

    @Test
    void naturalLanguageReportHasNoCodeNames() {
        Clues c = ClueExtractor.extract("Overdue report lists books that are not late yet",
                TestFixtures.issue("01-overdue-shows-books-not-late"));
        assertThat(c.frames()).isEmpty();
        assertThat(c.expected()).isNotNull();
    }
}
