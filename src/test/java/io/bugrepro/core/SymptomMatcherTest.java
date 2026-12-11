package io.bugrepro.core;

import io.bugrepro.TestFixtures;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.retrieval.ClueExtractor;
import io.bugrepro.retrieval.Clues;
import io.bugrepro.sandbox.TestResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SymptomMatcherTest {

    static CodeIndex index;
    static final String TEST = "io.example.library.FineCalculatorBugReproTest";

    @BeforeAll
    static void build() {
        index = TestFixtures.exampleIndex();
    }

    private static TestResult failed(String type, String msg, String trace) {
        return new TestResult(TestResult.Status.FAILED, type, msg, trace, "", 1);
    }

    @Test
    void acceptsTheReportedExceptionFromProjectCode() {
        Clues c = ClueExtractor.extract("crash", TestFixtures.issue("03-fine-crash-for-unreturned-loan"));
        TestResult r = failed("java.lang.NullPointerException", "x",
                "at io.example.library.FineCalculator.daysLate(FineCalculator.java:22)\nat " + TEST + ".t(X.java:9)");
        assertThat(SymptomMatcher.judge(r, c, index, TEST).matches()).isTrue();
    }

    @Test
    void rejectsADifferentException() {
        Clues c = ClueExtractor.extract("crash", TestFixtures.issue("03-fine-crash-for-unreturned-loan"));
        TestResult r = failed("java.lang.IllegalArgumentException", "no such loan: L1",
                "at io.example.library.LibraryService.require(LibraryService.java:82)");
        assertThat(SymptomMatcher.judge(r, c, index, TEST).matches()).isFalse();
    }

    @Test
    void rejectsAssertThrowsMismatchEvenWhenTheReportHasAnExpectedValue() {
        Clues c = ClueExtractor.extract("crash", TestFixtures.issue("03-fine-crash-for-unreturned-loan"));
        TestResult r = failed("org.opentest4j.AssertionFailedError",
                "Unexpected exception type thrown, expected: <java.lang.NullPointerException> but was: <java.lang.IllegalArgumentException>", "");
        assertThat(SymptomMatcher.judge(r, c, index, TEST).matches()).isFalse();
    }

    @Test
    void acceptsAssertionFailureForWrongResultReports() {
        Clues c = ClueExtractor.extract("Overdue report", TestFixtures.issue("01-overdue-shows-books-not-late"));
        TestResult r = failed("org.opentest4j.AssertionFailedError", "expected: <0> but was: <1>", "");
        assertThat(SymptomMatcher.judge(r, c, index, TEST).matches()).isTrue();
    }

    @Test
    void rejectsSetupErrorsAndExceptionsFromTheTestItself() {
        Clues c = ClueExtractor.extract("Overdue report", TestFixtures.issue("01-overdue-shows-books-not-late"));
        assertThat(SymptomMatcher.judge(failed("java.lang.NoClassDefFoundError", "x", ""), c, index, TEST).matches()).isFalse();
        TestResult npeInTest = failed("java.lang.NullPointerException", "x", "at " + TEST + ".t(X.java:5)");
        assertThat(SymptomMatcher.judge(npeInTest, c, index, TEST).matches()).isFalse();
    }

    @Test
    void passingOrUncompiledTestsNeverMatch() {
        Clues c = ClueExtractor.extract("x", "y");
        assertThat(SymptomMatcher.judge(new TestResult(TestResult.Status.PASSED, null, null, null, "", 1), c, index, TEST).matches()).isFalse();
        assertThat(SymptomMatcher.judge(new TestResult(TestResult.Status.COMPILE_ERROR, null, null, null, "", 1), c, index, TEST).matches()).isFalse();
    }
}
