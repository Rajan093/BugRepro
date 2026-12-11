package io.bugrepro.core;

import io.bugrepro.index.ClassNode;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.index.MethodNode;
import io.bugrepro.llm.ChatMessage;
import io.bugrepro.llm.ChatModel;
import io.bugrepro.llm.ChatOptions;
import io.bugrepro.llm.ChatResult;
import io.bugrepro.llm.CodeExtractor;
import io.bugrepro.llm.LlmException;
import io.bugrepro.retrieval.Clues;
import io.bugrepro.retrieval.ContextPack;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.RunContainer;
import io.bugrepro.sandbox.TestResult;
import io.bugrepro.sandbox.TestRunner;
import io.bugrepro.util.Text;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The generate -> compile -> run -> check loop. The LLM only writes the test method; everything else is plain code.
 * SINGLE mode stops after one attempt (the LIBRO-style baseline, same model and same context).
 */
public final class AgentLoop {

    public enum Mode { AGENT, SINGLE }

    public record LoopResult(boolean reproduced, List<AttemptRecord> attempts, TestTemplate.Wrapped finalTest,
                             TestResult lastResult, TestTemplate.Wrapped lastTest) {}

    private static final Pattern ABSTRACT = Pattern.compile("(\\w+) is abstract; cannot be instantiated");
    private static final Pattern SYMBOL = Pattern.compile("symbol:\\s+(method|class|variable)\\s+(\\w+)");
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(120);

    static final String SYSTEM = """
            You are an expert Java developer. You write JUnit tests that reproduce bug reports.
            Rules:
            - Reply with exactly one ```java code block and nothing else.
            - The block holds ONE test method (and, only if needed, small private helper methods).
              No package line, no imports, no class declaration.
            - The test must FAIL on the current buggy code because of the reported bug, and PASS once the bug is fixed.
            - Use only classes and methods shown in the context. Reach the suspect code through the call path shown.
            - Wrong result: assert the CORRECT value the report expects, e.g. assertEquals(expected, actual).
            - Crash (the code throws but should not): call the code so the exception propagates out of the test.
              Do not catch it, and do not use assertThrows or @Test(expected=...).
            - Wrong exception (the report says it should throw a DIFFERENT exception): assert the expected one, with
              assertThrows(Expected.class, () -> ...) in JUnit 5, or try { ...; fail("expected Expected"); }
              catch (Expected e) { } in JUnit 4/3.
            - Call the project's own code. Never copy or re-create the buggy logic inside the test.
            - Keep it short and deterministic: no randomness, no sleeps, no network.
            """;

    private final TestRunner runner = new TestRunner();

    public LoopResult run(ContextPack pack, Clues clues, CodeIndex index, ChatModel model, RunContainer c,
                          ProjectInfo p, Mode mode, int maxAttempts, EventSink sink) {
        List<AttemptRecord> attempts = new ArrayList<>();
        String feedback = "";
        TestResult last = null;
        TestTemplate.Wrapped lastTest = null;
        int max = mode == Mode.SINGLE ? 1 : maxAttempts;
        java.util.Set<String> named = SymptomMatcher.namedProjectClasses(clues, index);

        for (int n = 1; n <= max; n++) {
            AttemptRecord a = new AttemptRecord();
            a.n = n;
            String userMsg = pack.render() + "\n" + task(pack, clues) + feedback;
            ChatResult reply;
            try {
                reply = model.chat(List.of(ChatMessage.system(SYSTEM + junitRule(pack)), ChatMessage.user(userMsg)),
                        new ChatOptions(maxReplyTokens(model), Math.min(0.8, 0.2 * (n - 1))));
            } catch (LlmException e) {
                a.outcome = "LLM_ERROR";
                a.summary = e.getMessage();
                attempts.add(a);
                emit(sink, a);
                break;
            }
            a.inputTokens = reply.inputTokens();
            a.outputTokens = reply.outputTokens();
            a.llmMillis = reply.millis();
            a.cached = reply.cached();

            String code = CodeExtractor.extract(reply.text());
            TestTemplate.Wrapped w = TestTemplate.wrap(pack, code);
            a.code = w.source();
            lastTest = w;
            TestResult r = runner.run(c, p, w.pkg(), w.className(), w.source(), "/work/gen/a" + n, TEST_TIMEOUT);
            last = r;
            a.runMillis = r.millis();
            a.failureType = r.simpleFailureType();

            SymptomMatcher.Judgement j = SymptomMatcher.judge(r, clues, index, w.fqcn(), w.source());
            if (j.matches() && !named.isEmpty()) {
                // A test that fails without ever running the classes the report is about (e.g. it re-implements the
                // buggy conversion itself) would keep failing after the fix: not a reproduction.
                java.util.Set<String> loaded = runner.loadedClasses(c, "/work/gen/a" + n);
                if (loaded != null && !SymptomMatcher.reached(named, loaded)) {
                    j = new SymptomMatcher.Judgement(false, "the test never runs " + shortNames(named)
                            + ", where the report says the bug is; call the project's code instead of re-creating its logic");
                }
            }
            if (j.matches()) {
                // Run twice more: a reproduction must fail the same way every time.
                boolean stable = true;
                for (int k = 0; k < 2 && stable; k++) {
                    TestResult again = runner.run(c, p, w.pkg(), w.className(), w.source(), "/work/gen/a" + n + "r" + k, TEST_TIMEOUT);
                    stable = again.status() == TestResult.Status.FAILED
                            && again.simpleFailureType().equals(r.simpleFailureType());
                }
                if (stable) {
                    a.outcome = "REPRODUCED";
                    a.summary = r.summary() + " (" + j.reason() + ")";
                    attempts.add(a);
                    emit(sink, a);
                    return new LoopResult(true, attempts, w, r, w);
                }
                a.outcome = "FLAKY";
                a.summary = "failed, but not every time: " + r.summary();
                feedback = previous(w, attempts) + "### Result\nThe test failed only some of the time. Make it deterministic.\n";
            } else {
                a.outcome = switch (r.status()) {
                    case COMPILE_ERROR -> "COMPILE_ERROR";
                    case PASSED -> "PASSED";
                    case NO_TESTS -> "NO_TESTS";
                    case TIMEOUT -> "TIMEOUT";
                    case FAILED -> "WRONG_FAILURE";
                };
                a.summary = r.status() == TestResult.Status.FAILED ? r.summary() + " (" + j.reason() + ")" : r.summary();
                feedback = previous(w, attempts) + feedbackFor(r, j, clues, index, pack)
                        + (pack.entryHint.isBlank() ? "" : "Tip: the simplest way in is to call " + pack.entryHint
                        + " directly with objects you create, like the example test does.\n");
            }
            attempts.add(a);
            emit(sink, a);
        }
        return new LoopResult(false, attempts, null, last, lastTest);
    }

    private static String junitRule(ContextPack pack) {
        return switch (pack.junit) {
            case "5" -> "- Use JUnit 5: annotate with @Test (org.junit.jupiter.api.Test); assertions from Assertions.\n";
            case "3" -> "- Use JUnit 3: a public void method whose name starts with \"test\"; use assertEquals/assertTrue from TestCase.\n";
            default -> "- Use JUnit 4: annotate with @Test (org.junit.Test); assertions from org.junit.Assert.\n";
        };
    }

    /**
     * A test method fits in 1500 tokens, which keeps the local model fast. Hosted models may be reasoning models whose
     * thinking counts against the same cap: at 1500 they can spend it all thinking and return no code at all.
     */
    static int maxReplyTokens(ChatModel model) {
        return model.remote() ? 8000 : 1500;
    }

    private static String shortNames(java.util.Set<String> fqcns) {
        return String.join(" / ", fqcns.stream().limit(3).map(f -> f.substring(f.lastIndexOf('.') + 1)).toList());
    }

    private static String task(ContextPack pack, Clues clues) {
        StringBuilder sb = new StringBuilder("### Your task\n");
        if (clues.expectedException() != null) {
            sb.append("The report says the code should throw ").append(clues.expectedException())
                    .append(" instead of what it does now: assert that ").append(clues.expectedException())
                    .append(" is thrown (see the rules).\n");
        }
        sb.append("Write the test method. It will be placed in `public class ")
                .append(TestTemplate.className(pack)).append("`");
        if (!pack.targetPackage.isEmpty()) sb.append(" in package `").append(pack.targetPackage).append("`");
        sb.append(", which already has these imports:\n");
        pack.imports.stream().limit(30).forEach(i -> sb.append(i).append('\n'));
        return sb.append('\n').toString();
    }

    private static String previous(TestTemplate.Wrapped w, List<AttemptRecord> attempts) {
        StringBuilder sb = new StringBuilder("### Earlier attempts\n");
        for (AttemptRecord a : attempts) sb.append("- attempt ").append(a.n).append(": ").append(Text.truncate(a.summary, 200)).append('\n');
        sb.append("\n### Your last attempt\n```java\n").append(Text.truncate(w.source(), 4000)).append("\n```\n");
        return sb.toString();
    }

    private static String feedbackFor(TestResult r, SymptomMatcher.Judgement j, Clues clues, CodeIndex index, ContextPack pack) {
        return switch (r.status()) {
            case COMPILE_ERROR -> "### Result: it did not compile\n" + Text.firstLines(r.output(), 15) + "\n"
                    + symbolHelp(r.output(), index)
                    + "Fix the compile errors. Use only methods listed in the context.\n";
            case PASSED -> {
                boolean widened = pack.widen(3);
                StringBuilder sb = new StringBuilder("### Result: the test PASSED, so it did not trigger the bug.\n");
                if (!clues.quoted().isEmpty()) {
                    sb.append("Use the inputs from the report: ").append(String.join(" | ", clues.quoted().stream().limit(5).toList())).append('\n');
                }
                sb.append("Assert the CORRECT behaviour the report expects, so the current code fails the assertion.\n");
                if (widened) sb.append("More related code was added to the context above.\n");
                yield sb.toString();
            }
            case NO_TESTS -> "### Result: no test method was found.\nWrite one public void method with no parameters"
                    + (pack.junit.equals("3") ? " whose name starts with \"test\".\n" : " annotated with @Test.\n");
            case TIMEOUT -> "### Result: the test timed out. Avoid infinite loops and very large inputs.\n";
            case FAILED -> "### Result: the test failed, but not because of the reported bug.\n"
                    + r.simpleFailureType() + ": " + Text.truncate(r.failureMessage(), 300) + "\n"
                    + Text.firstLines(r.trace(), 6) + "\n" + j.reason() + "\n"
                    + (clues.expectedException() != null
                    ? "The report expects " + clues.expectedException() + ": assert that it is thrown.\n"
                    : clues.exceptionTypes().isEmpty()
                    ? "The test should fail on an assertion that checks the behaviour the report describes.\n"
                    : "The report mentions " + String.join("/", clues.exceptionTypes()) + "; let that exception propagate.\n");
        };
    }

    /** For "cannot find symbol" errors, suggests the closest real names from the index. */
    static String symbolHelp(String javacOutput, CodeIndex index) {
        Matcher m = SYMBOL.matcher(javacOutput == null ? "" : javacOutput);
        Set<String> missing = new LinkedHashSet<>();
        while (m.find()) missing.add(m.group(1) + ":" + m.group(2));
        StringBuilder sb = new StringBuilder();
        for (String s : missing) {
            String kind = s.substring(0, s.indexOf(':'));
            String name = s.substring(s.indexOf(':') + 1);
            List<String> hints = new ArrayList<>();
            if (kind.equals("class")) {
                index.classes.values().stream().filter(c -> !c.inTestFile)
                        .sorted(Comparator.comparingInt((ClassNode c) -> Text.distance(c.simpleName, name)))
                        .limit(3).forEach(c -> hints.add("class " + c.fqcn));
            } else if (kind.equals("method")) {
                Map<String, Integer> best = new LinkedHashMap<>();
                for (MethodNode mn : index.productionMethods()) {
                    if (!index.callableFromTest(mn)) continue;
                    best.put(mn.id, Text.distance(mn.name, name));
                }
                best.entrySet().stream().sorted(Map.Entry.comparingByValue()).limit(4)
                        .forEach(e -> hints.add(index.methods.get(e.getKey()).classFqcn + ": " + index.methods.get(e.getKey()).signature));
            }
            if (!hints.isEmpty()) sb.append("`").append(name).append("` does not exist. Did you mean:\n")
                    .append(String.join("\n", hints)).append('\n');
        }
        Matcher ab = ABSTRACT.matcher(javacOutput == null ? "" : javacOutput);
        Set<String> abstracts = new LinkedHashSet<>();
        while (ab.find()) abstracts.add(ab.group(1));
        if (!abstracts.isEmpty()) sb.append(io.bugrepro.retrieval.ContextBuilder.constructionHints(index, abstracts));
        if (javacOutput != null && javacOutput.contains("cannot be converted to") && javacOutput.contains("BugReproTest.")) {
            sb.append("Do not declare your own classes or interfaces that shadow project types; use the project's classes.\n");
        }
        if (javacOutput != null && javacOutput.contains("has private access")) {
            sb.append("Something you used is private. Call it through the public call path shown in the context.\n");
        }
        return sb.toString();
    }

    private static void emit(EventSink sink, AttemptRecord a) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", "attempt");
        e.put("n", a.n);
        e.put("outcome", a.outcome);
        e.put("summary", a.summary);
        e.put("code", a.code);
        e.put("llmMillis", a.llmMillis);
        e.put("runMillis", a.runMillis);
        sink.event(e);
    }
}
