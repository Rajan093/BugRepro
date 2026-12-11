package io.bugrepro.core;

import io.bugrepro.TestFixtures;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.retrieval.ClueExtractor;
import io.bugrepro.retrieval.Clues;
import io.bugrepro.sandbox.TestResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** "Should throw X instead of Y" reports, and the check that a test really runs the code the report names. */
class ExpectedExceptionTest {

    static CodeIndex index;
    static final String TEST = "io.example.library.FineCalculatorBugReproTest";

    // Shaped like google/gson#3196 (GitHub issue template).
    static final String WRONG_EXCEPTION_REPORT = """
            # Description
            The java.time adapters leak JDK validation exceptions.
            ## Expected behavior
            `Gson#fromJson` throws `JsonSyntaxException`, preserving the JDK exception as its cause.
            ## Actual behavior
            `LocalDate.of(...)` throws `DateTimeException` directly through Gson's public API.
            """;

    @BeforeAll
    static void build() {
        index = TestFixtures.exampleIndex();
    }

    private static TestResult failed(String type, String msg, String trace) {
        return new TestResult(TestResult.Status.FAILED, type, msg, trace, "", 1);
    }

    @Test
    void findsTheExpectedExceptionInTemplateSections() {
        assertThat(ClueExtractor.extract("leak", WRONG_EXCEPTION_REPORT).expectedException()).isEqualTo("JsonSyntaxException");
    }

    @Test
    void findsShouldThrow() {
        assertThat(ClueExtractor.extract("t", "parse(null) should throw IllegalArgumentException but returns 0")
                .expectedException()).isEqualTo("IllegalArgumentException");
        assertThat(ClueExtractor.extract("t", "It should throw an `java.lang.IllegalStateException` here").expectedException())
                .isEqualTo("IllegalStateException");
    }

    @Test
    void noExpectedExceptionForOrdinaryCrashReports() {
        assertThat(ClueExtractor.extract("t", "calling foo() should not throw NullPointerException").expectedException()).isNull();
        assertThat(ClueExtractor.extract("crash", TestFixtures.issue("03-fine-crash-for-unreturned-loan")).expectedException()).isNull();
        assertThat(ClueExtractor.extract("t", "should throw an exception for bad input").expectedException()).isNull();
    }

    @Test
    void lettingTheCurrentExceptionEscapeIsNotAReproduction() {
        Clues c = ClueExtractor.extract("leak", WRONG_EXCEPTION_REPORT);
        TestResult r = failed("java.time.DateTimeException", "Invalid value for MonthOfYear: 13",
                "at io.example.library.FineCalculator.daysLate(FineCalculator.java:22)");
        String bare = "@Test public void t() { gson.fromJson(json, LocalDate.class); }";
        assertThat(SymptomMatcher.judge(r, c, index, TEST, bare).matches()).isFalse();
    }

    @Test
    void assertingTheExpectedExceptionIsAReproduction() {
        Clues c = ClueExtractor.extract("leak", WRONG_EXCEPTION_REPORT);
        String good = "@Test public void t() { assertThrows(JsonSyntaxException.class, () -> gson.fromJson(json, LocalDate.class)); }";
        TestResult mismatch = failed("org.opentest4j.AssertionFailedError",
                "Unexpected exception type thrown, expected: <com.google.gson.JsonSyntaxException> but was: <java.time.DateTimeException>",
                "at " + TEST + ".t(X.java:9)");
        assertThat(SymptomMatcher.judge(mismatch, c, index, TEST, good).matches()).isTrue();
        // JUnit 4 style try/fail/catch(Expected): the current exception escapes from project code.
        TestResult escaped = failed("java.time.DateTimeException", "Invalid value",
                "at io.example.library.FineCalculator.daysLate(FineCalculator.java:22)\nat " + TEST + ".t(X.java:9)");
        String junit4 = "try { gson.fromJson(json, LocalDate.class); fail(); } catch (JsonSyntaxException e) { }";
        assertThat(SymptomMatcher.judge(escaped, c, index, TEST, junit4).matches()).isTrue();
        // Failing with the expected exception means the test is wrong (or the code already behaves).
        TestResult same = failed("com.google.gson.JsonSyntaxException", "x", "at " + TEST + ".t(X.java:9)");
        assertThat(SymptomMatcher.judge(same, c, index, TEST, good).matches()).isFalse();
    }

    @Test
    void namedClassesMustBeReached() {
        Clues c = ClueExtractor.extract("crash", TestFixtures.issue("03-fine-crash-for-unreturned-loan"));
        Set<String> named = SymptomMatcher.namedProjectClasses(c, index);
        assertThat(named).contains("io.example.library.FineCalculator");
        assertThat(SymptomMatcher.reached(named, Set.of("io.example.library.FineCalculator", "io.example.library.Loan"))).isTrue();
        assertThat(SymptomMatcher.reached(named, Set.of("io.example.library.FineCalculator.Inner"))).isTrue();
        assertThat(SymptomMatcher.reached(named, Set.of("io.example.library.Book"))).isFalse();
    }
}
