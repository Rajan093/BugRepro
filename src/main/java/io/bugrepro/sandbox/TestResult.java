package io.bugrepro.sandbox;

import io.bugrepro.util.Text;

/** Outcome of compiling and running one generated test class. */
public record TestResult(Status status, String failureType, String failureMessage, String trace,
                         String output, long millis) {

    public enum Status { COMPILE_ERROR, PASSED, FAILED, NO_TESTS, TIMEOUT }

    public String simpleFailureType() {
        if (failureType == null) return "";
        int dot = failureType.lastIndexOf('.');
        String s = dot >= 0 ? failureType.substring(dot + 1) : failureType;
        int dollar = s.lastIndexOf('$');
        return dollar >= 0 ? s.substring(dollar + 1) : s;
    }

    public String summary() {
        return switch (status) {
            case COMPILE_ERROR -> "compile error: " + Text.firstLines(output, 3);
            case PASSED -> "test passed (bug not triggered)";
            case NO_TESTS -> "no runnable test found: " + Text.firstLines(output, 2);
            case TIMEOUT -> "test timed out";
            case FAILED -> "fails: " + simpleFailureType()
                    + (failureMessage == null || failureMessage.isBlank() ? "" : ": " + Text.truncate(failureMessage, 200));
        };
    }
}
