package io.bugrepro.core;

import io.bugrepro.TestFixtures;
import io.bugrepro.github.Issue;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.ProjectPreparer;
import io.bugrepro.sandbox.RunContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whole pipeline on the demo project with a fake model: sandbox, Maven build, code graph, retrieval,
 * a first answer that doesn't compile, feedback, and a second answer that reproduces the bug.
 * Needs Docker and the runner image, so it only runs when BUGREPRO_E2E=true (CI sets it).
 */
@EnabledIfEnvironmentVariable(named = "BUGREPRO_E2E", matches = "true")
class EndToEndTest {

    private static final String BROKEN = "```java\n@Test\nvoid repro() { new FineCalculator(25).fineFour(null, null); }\n```";
    private static final String CORRECT = """
            ```java
            @Test
            void fineForUnreturnedLoanIsCountedUpToToday() {
                Book book = new Book("b1", "Dune", "Frank Herbert");
                Member member = new Member("m1", "Asha", "asha@example.com");
                LocalDate due = LocalDate.of(2026, 3, 16);
                Loan loan = new Loan("L1", book, member, due.minusDays(14), due);
                assertEquals(75, new FineCalculator(25).fineFor(loan, due.plusDays(3)));
            }
            ```""";

    @Test
    void reproducesTheStackTraceIssueAfterOneCompileError() {
        AppContext app = new AppContext();
        FakeChatModel model = new FakeChatModel(List.of(BROKEN, CORRECT));
        try (RunContainer c = RunContainer.start("e2e-" + System.currentTimeMillis())) {
            c.copyIn(TestFixtures.EXAMPLE.toAbsolutePath(), "/work/repo");
            ProjectInfo p = new ProjectPreparer().prepare(c, "/work/repo", s -> { });
            c.disconnectNetwork();
            RunResult r = new RunResult();
            app.session.reproduce(c, p, Issue.fromText(TestFixtures.issue("03-fine-crash-for-unreturned-loan")),
                    model, AgentLoop.Mode.AGENT, 5, r, EventSink.NONE);

            assertThat(r.verdict).isEqualTo("REPRODUCED");
            assertThat(r.attempts).extracting(a -> a.outcome).containsExactly("COMPILE_ERROR", "REPRODUCED");
            assertThat(r.attempts.get(1).failureType).isEqualTo("NullPointerException");
            assertThat(r.testPath).isEqualTo("src/test/java/io/example/library/FineCalculatorBugReproTest.java");
            // The retry prompt carried the compiler error and a suggestion for the misspelled method.
            assertThat(model.prompts.get(1)).contains("did not compile").contains("fineFor");
        }
    }
}
