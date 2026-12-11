package io.bugrepro.sandbox;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestRunnerParseTest {

    @Test
    void parsesJUnitCoreFailure() {
        String out = """
                JUnit version 4.12
                .E
                Time: 0.01
                There was 1 failure:
                1) repro(org.apache.commons.csv.CSVLexerBugReproTest)
                java.lang.AssertionError: expected:<a> but was:<b>
                	at org.junit.Assert.fail(Assert.java:88)
                	at org.apache.commons.csv.CSVLexerBugReproTest.repro(CSVLexerBugReproTest.java:20)

                FAILURES!!!
                Tests run: 1,  Failures: 1
                """;
        TestResult r = TestRunner.parseJUnit4Failure(out, 5);
        assertThat(r.status()).isEqualTo(TestResult.Status.FAILED);
        assertThat(r.simpleFailureType()).isEqualTo("AssertionError");
        assertThat(r.failureMessage()).contains("expected:<a>");
        assertThat(r.trace()).contains("CSVLexerBugReproTest.repro");
    }

    @Test
    void parsesJupiterXmlReport() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite name="JUnit Jupiter" tests="1" failures="1">
                <testcase name="repro()" classname="io.example.library.FineCalculatorBugReproTest">
                <failure message="boom" type="java.lang.NullPointerException">java.lang.NullPointerException: boom
                	at io.example.library.FineCalculator.daysLate(FineCalculator.java:22)
                </failure></testcase></testsuite>
                """;
        TestResult r = TestRunner.parseJupiterReport(xml, "", 3);
        assertThat(r.status()).isEqualTo(TestResult.Status.FAILED);
        assertThat(r.simpleFailureType()).isEqualTo("NullPointerException");
        assertThat(r.trace()).contains("FineCalculator.daysLate");
    }

    @Test
    void emptyReportMeansNoTests() {
        assertThat(TestRunner.parseJupiterReport("", "", 1).status()).isEqualTo(TestResult.Status.NO_TESTS);
    }
}
