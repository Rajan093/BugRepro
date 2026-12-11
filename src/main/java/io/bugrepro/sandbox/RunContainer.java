package io.bugrepro.sandbox;

import io.bugrepro.util.ExecResult;
import io.bugrepro.util.Shell;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * A fresh sandbox container for one run. Network is on while the repo is cloned and built,
 * then disconnected before any generated test runs. Removed on close.
 */
public final class RunContainer implements AutoCloseable {

    private final String name;

    private RunContainer(String name) {
        this.name = name;
    }

    public static String image() {
        String v = System.getenv("BUGREPRO_RUNNER_IMAGE");
        return v == null || v.isBlank() ? "bugrepro-runner:latest" : v;
    }

    public static RunContainer start(String runId) {
        String name = "bugrepro-run-" + runId.replaceAll("[^a-zA-Z0-9_.-]", "-");
        Shell.run(List.of("docker", "rm", "-f", name), Duration.ofSeconds(30));
        List<String> cmd = new ArrayList<>(List.of("docker", "run", "-d", "--name", name,
                "--label", "bugrepro=run",
                "--memory", env("BUGREPRO_RUN_MEMORY", "3g"),
                "--cpus", env("BUGREPRO_RUN_CPUS", "2"),
                "--pids-limit", "2048",
                "-v", "bugrepro-m2:/root/.m2",
                "-v", "bugrepro-gradle:/root/.gradle",
                image(), "sleep", "infinity"));
        ExecResult r = Shell.run(cmd, Duration.ofMinutes(2));
        if (!r.ok()) throw new SandboxException("could not start sandbox container: " + r.combined());
        return new RunContainer(name);
    }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? def : v;
    }

    public String name() { return name; }

    /** Runs a bash script inside the container, killed after the timeout. */
    public ExecResult exec(String script, Duration timeout) {
        long secs = Math.max(5, timeout.toSeconds());
        return Shell.run(List.of("docker", "exec", "-i", name, "timeout", "--kill-after=10",
                Long.toString(secs), "bash", "-s"), timeout.plusSeconds(30), script);
    }

    public void writeFile(String path, String content) {
        ExecResult r = Shell.run(List.of("docker", "exec", "-i", name, "sh", "-c",
                "mkdir -p \"$(dirname \"$1\")\" && cat > \"$1\"", "sh", path), Duration.ofSeconds(60), content);
        if (!r.ok()) throw new SandboxException("could not write " + path + ": " + r.combined());
    }

    public String readFile(String path) {
        ExecResult r = Shell.run(List.of("docker", "exec", name, "cat", path), Duration.ofSeconds(60));
        return r.ok() ? r.stdout() : null;
    }

    public void copyOut(String containerPath, Path hostPath) {
        ExecResult r = Shell.run(List.of("docker", "cp", name + ":" + containerPath, hostPath.toString()),
                Duration.ofMinutes(5));
        if (!r.ok()) throw new SandboxException("could not copy " + containerPath + " out: " + r.combined());
    }

    public void copyIn(Path hostPath, String containerPath) {
        ExecResult r = Shell.run(List.of("docker", "cp", hostPath.toString(), name + ":" + containerPath),
                Duration.ofMinutes(5));
        if (!r.ok()) throw new SandboxException("could not copy " + hostPath + " in: " + r.combined());
    }

    /** Cuts the container off from every network. Tests run after this. */
    public void disconnectNetwork() {
        ExecResult nets = Shell.run(List.of("docker", "inspect", "-f",
                "{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}", name), Duration.ofSeconds(30));
        for (String net : nets.stdout().trim().split("\\s+")) {
            if (!net.isBlank()) {
                Shell.run(List.of("docker", "network", "disconnect", "-f", net, name), Duration.ofSeconds(30));
            }
        }
    }

    @Override
    public void close() {
        Shell.run(List.of("docker", "rm", "-f", name), Duration.ofMinutes(1));
    }
}
