package io.bugrepro;

import io.bugrepro.index.CodeIndex;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Builds the code index of the bundled demo project straight from disk (no Docker needed). */
public final class TestFixtures {

    public static final Path EXAMPLE = Path.of("examples/library-service");

    private TestFixtures() {}

    public static CodeIndex exampleIndex() {
        return CodeIndex.build(List.of(
                new CodeIndex.SourceRoot(EXAMPLE.resolve("src/main/java"), "src/main/java", false),
                new CodeIndex.SourceRoot(EXAMPLE.resolve("src/test/java"), "src/test/java", true)));
    }

    public static String issue(String name) {
        try {
            return Files.readString(EXAMPLE.resolve("issues").resolve(name + ".md"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
