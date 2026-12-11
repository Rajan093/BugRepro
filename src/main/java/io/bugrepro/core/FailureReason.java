package io.bugrepro.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A short, human label for why a run did not reproduce the bug (null when it did, or is still running). */
public final class FailureReason {

    private static final Pattern HTTP_STATUS = Pattern.compile("HTTP (\\d{3})");

    private FailureReason() {}

    public static String of(RunResult r) {
        if (r == null || r.verdict == null || "REPRODUCED".equals(r.verdict)) return null;
        String reason = r.reason == null ? "" : r.reason;
        if (reason.contains("git clone failed")) return "Couldn't clone the repo";
        if ("SETUP_ERROR".equals(r.verdict)) return "Repo couldn't be built";
        if (reason.startsWith("Interrupted")) return "Interrupted";
        AttemptRecord last = r.attempts == null || r.attempts.isEmpty() ? null : r.attempts.get(r.attempts.size() - 1);
        if (last == null) return "ERROR".equals(r.verdict) ? errorLabel(reason) : "No test produced";
        return switch (last.outcome == null ? "" : last.outcome) {
            case "LLM_ERROR" -> modelError(last.summary == null ? reason : last.summary);
            case "COMPILE_ERROR" -> "Test didn't compile";
            case "PASSED", "NO_TESTS" -> "Bug not triggered";
            case "WRONG_FAILURE" -> "Failed for another reason";
            case "TIMEOUT" -> "Test timed out";
            case "FLAKY" -> "Flaky test";
            default -> errorLabel(reason);
        };
    }

    static String modelError(String text) {
        Matcher m = HTTP_STATUS.matcher(text);
        if (!m.find()) return text.contains("failed:") ? "Network error" : "Model error";
        int status = Integer.parseInt(m.group(1));
        return switch (status) {
            case 401, 403 -> "API key rejected";
            case 402 -> "No credits";
            case 404 -> "Model not available";
            case 429 -> "Rate limited";
            default -> status >= 500 ? "Provider error" : "Model error";
        };
    }

    private static String errorLabel(String reason) {
        String lower = reason.toLowerCase();
        if (lower.contains("github") || lower.contains("issue")) return "Couldn't read the issue";
        if (lower.contains("clone")) return "Couldn't clone the repo";
        return "Error";
    }
}
