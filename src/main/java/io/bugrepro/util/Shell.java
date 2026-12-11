package io.bugrepro.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Runs an external command with a timeout, capturing stdout and stderr. */
public final class Shell {

    private static final int MAX_OUTPUT = 400_000;

    private Shell() {}

    public static ExecResult run(List<String> cmd, Duration timeout) {
        return run(cmd, timeout, null);
    }

    public static ExecResult run(List<String> cmd, Duration timeout, String stdin) {
        long start = System.currentTimeMillis();
        Process p;
        try {
            p = new ProcessBuilder(cmd).start();
        } catch (IOException e) {
            return new ExecResult(-1, "", "could not start " + cmd.get(0) + ": " + e.getMessage(), false, 0);
        }
        CompletableFuture<String> out = readAsync(p.getInputStream());
        CompletableFuture<String> err = readAsync(p.getErrorStream());
        try (OutputStream os = p.getOutputStream()) {
            if (stdin != null) {
                os.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
            // process may have exited early
        }
        boolean finished;
        try {
            finished = p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                p.waitFor(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            finished = false;
        }
        String o = join(out);
        String e = join(err);
        int code = finished ? p.exitValue() : -1;
        return new ExecResult(code, o, e, !finished, System.currentTimeMillis() - start);
    }

    private static CompletableFuture<String> readAsync(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            try (in) {
                byte[] bytes = in.readAllBytes();
                String s = new String(bytes, StandardCharsets.UTF_8);
                return s.length() > MAX_OUTPUT ? s.substring(0, MAX_OUTPUT) + "\n...[truncated]" : s;
            } catch (IOException ex) {
                return "";
            }
        });
    }

    private static String join(CompletableFuture<String> f) {
        try {
            return f.get(10, TimeUnit.SECONDS);
        } catch (Exception ex) {
            return "";
        }
    }
}
