package io.bugrepro.core;

import io.bugrepro.llm.ProviderRegistry;
import io.bugrepro.store.RunStore;
import io.bugrepro.store.SettingsStore;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Shared wiring for the web app and the CLI. Paths and switches come from environment variables. */
public final class AppContext {

    public final Path dataDir = Path.of(env("BUGREPRO_DATA", "data")).toAbsolutePath();
    public final Path examplesDir = Path.of(env("BUGREPRO_EXAMPLES", "examples")).toAbsolutePath();
    public final Path evalDir = Path.of(env("BUGREPRO_EVAL", "eval")).toAbsolutePath();
    public final boolean demoMode = Boolean.parseBoolean(env("BUGREPRO_DEMO", "false"));
    public final List<String> allowedRepos = Arrays.stream(env("BUGREPRO_ALLOWED_REPOS", "").split(","))
            .map(String::trim).filter(s -> !s.isEmpty()).toList();

    public final SettingsStore settings = new SettingsStore(dataDir);
    public final ProviderRegistry providers = new ProviderRegistry(settings, dataDir);
    public final RunStore store = new RunStore(dataDir.resolve("bugrepro.db"));
    public final ReproSession session = new ReproSession(this);
    public final Pipeline pipeline = new Pipeline(this);

    public static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? def : v;
    }

    /** In the public demo only listed repos (and the bundled examples) may be built. */
    public boolean repoAllowed(String repo) {
        if (repo.startsWith("examples/")) return true;
        if (allowedRepos.isEmpty()) return !demoMode;
        String norm = repo.toLowerCase().replaceAll("\\.git$", "").replaceAll("/+$", "");
        return allowedRepos.stream().anyMatch(a -> norm.equals(a.toLowerCase().replaceAll("/+$", "")));
    }
}
