package io.bugrepro.util;

/** Result of running an external command. */
public record ExecResult(int exitCode, String stdout, String stderr, boolean timedOut, long millis) {

    public boolean ok() {
        return exitCode == 0 && !timedOut;
    }

    public String combined() {
        String out = stdout == null ? "" : stdout;
        String err = stderr == null ? "" : stderr;
        return (err.isBlank() ? out : out + "\n" + err).strip();
    }
}
