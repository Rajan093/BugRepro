package io.bugrepro.core;

import io.bugrepro.index.ClassNode;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.retrieval.Clues;
import io.bugrepro.sandbox.TestResult;

import java.util.Set;

/**
 * Decides whether a failing test failed *because of the reported bug*, without the fixed version:
 * the reported exception type if the report names one, otherwise an assertion failure (or a crash in project code
 * when the report talks about a crash).
 */
public final class SymptomMatcher {

    public record Judgement(boolean matches, String reason) {}

    private static final Set<String> SETUP_ERRORS = Set.of("NoClassDefFoundError", "ClassNotFoundException",
            "NoSuchMethodError", "NoSuchFieldError", "ExceptionInInitializerError", "UnsupportedClassVersionError",
            "LinkageError", "IllegalAccessError", "AbstractMethodError", "InaccessibleObjectException");

    private static final java.util.regex.Pattern EXCEPTION_ASSERT = java.util.regex.Pattern.compile(
            "(?i)unexpected exception|to be thrown|nothing was thrown|expected (?:exception|<?[\\w.]*(?:Exception|Error))");

    private SymptomMatcher() {}

    public static Judgement judge(TestResult r, Clues clues, CodeIndex index, String testFqcn) {
        return judge(r, clues, index, testFqcn, null);
    }

    /** @param testSource the generated test's source, used when the report expects a different exception (may be null) */
    public static Judgement judge(TestResult r, Clues clues, CodeIndex index, String testFqcn, String testSource) {
        if (r.status() != TestResult.Status.FAILED) return new Judgement(false, r.summary());
        String type = r.simpleFailureType();
        if (SETUP_ERRORS.contains(type)) {
            return new Judgement(false, "failed with a setup error (" + type + "), not the reported bug");
        }
        boolean assertion = isAssertion(type);
        String origin = origin(r.trace(), index, testFqcn);

        String msg = r.failureMessage() == null ? "" : r.failureMessage();
        // "Should throw X instead": the test must expect X, so that it passes once the code throws X.
        String expected = clues.expectedException();
        if (expected != null) {
            if (type.equals(expected)) {
                return new Judgement(false, "the test failed with " + expected + ", which is the exception the report wants; "
                        + "assert that " + expected + " is thrown instead of letting it escape");
            }
            if (testSource != null && !testSource.contains(expected)) {
                return new Judgement(false, "the report says the code should throw " + expected + " instead of what it does now; "
                        + "the test must assert that " + expected + " is thrown");
            }
            if (assertion) return new Judgement(true, "assertion failure: " + shorten(msg) + " (the report expects " + expected + ")");
            if (!origin.equals("test")) {
                return new Judgement(true, "throws " + type + " where the report expects " + expected);
            }
            return new Judgement(false, type + " was thrown by the test's own code, not by the project code");
        }
        if (assertion && EXCEPTION_ASSERT.matcher(msg).find()) {
            return new Judgement(false, "the test expected an exception (assertThrows) and got something else: "
                    + shorten(msg) + "; let the reported exception propagate instead");
        }
        if (!clues.exceptionTypes().isEmpty()) {
            if (clues.exceptionTypes().contains(type)) {
                if (origin.equals("test")) {
                    return new Judgement(false, type + " was thrown by the test's own code, not by the project code");
                }
                return new Judgement(true, "throws " + type + " as reported" + (origin.equals("project") ? " (from project code)" : ""));
            }
            return new Judgement(false, "the report mentions " + String.join("/", clues.exceptionTypes())
                    + " but the test failed with " + type);
        }
        if (assertion) return new Judgement(true, "assertion failure: " + shorten(r.failureMessage()));
        if (clues.crashWords() && origin.equals("project")) {
            return new Judgement(true, "crash in project code (" + type + ") as the report describes");
        }
        return new Judgement(false, "failed with " + type + (origin.equals("test") ? " thrown by the test's own code" : "")
                + ", which is not the reported symptom");
    }

    /**
     * Production classes the report names (stack frames, Class.method, class names), excluding exception types.
     * A reproduction should run at least one of them; a test that re-creates the logic itself never loads them.
     */
    public static java.util.Set<String> namedProjectClasses(Clues clues, CodeIndex index) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String f : clues.frames()) {
            String cls = f.substring(0, f.indexOf('#')).replace('$', '.');
            ClassNode c = index.classes.get(cls);
            if (c != null && !c.inTestFile) out.add(c.fqcn);
        }
        for (String n : clues.codeNames()) {
            String simple = n.contains(".") ? n.substring(0, n.indexOf('.')) : n;
            if (simple.endsWith("Exception") || simple.endsWith("Error")) continue;
            for (ClassNode c : index.classesBySimpleName(simple)) if (!c.inTestFile) out.add(c.fqcn);
        }
        return out;
    }

    /** True if any named class (or a class nested in it) was loaded. */
    public static boolean reached(java.util.Set<String> named, java.util.Set<String> loaded) {
        for (String n : named) {
            for (String l : loaded) if (l.equals(n) || l.startsWith(n + ".")) return true;
        }
        return false;
    }

    static boolean isAssertion(String type) {
        return type.contains("AssertionError") || type.contains("AssertionFailedError") || type.contains("ComparisonFailure")
                || type.contains("MultipleFailuresError") || type.contains("AssertionFailed");
    }

    /** "project" if the first non-library frame is production code, "test" if it's the generated test, else "library". */
    static String origin(String trace, CodeIndex index, String testFqcn) {
        if (trace == null) return "library";
        for (String line : trace.split("\n")) {
            String l = line.trim();
            if (!l.startsWith("at ")) continue;
            String call = l.substring(3);
            int paren = call.indexOf('(');
            if (paren > 0) call = call.substring(0, paren);
            int dot = call.lastIndexOf('.');
            if (dot <= 0) continue;
            String cls = call.substring(0, dot).replace('$', '.');
            if (cls.equals(testFqcn) || cls.startsWith(testFqcn + ".")) return "test";
            ClassNode c = index.classes.get(cls);
            if (c == null) {
                int d2 = cls.lastIndexOf('.');
                if (d2 > 0) c = index.classes.get(cls.substring(0, d2));
            }
            if (c != null) return c.inTestFile ? "test" : "project";
        }
        return "library";
    }

    private static String shorten(String s) {
        if (s == null) return "";
        return s.length() > 160 ? s.substring(0, 160) + "..." : s;
    }
}
