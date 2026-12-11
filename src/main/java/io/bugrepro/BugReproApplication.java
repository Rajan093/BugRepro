package io.bugrepro;

import io.bugrepro.cli.Cli;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Starts the web app, or runs a CLI command when the first argument is one (run, eval, index, ...). */
@SpringBootApplication
public class BugReproApplication {

    /** Held strongly: java.util.logging keeps loggers weakly, and a collected logger loses its level. */
    private static final java.util.logging.Logger LUCENE_LOG =
            java.util.logging.Logger.getLogger("org.apache.lucene.internal.vectorization");

    public static void main(String[] args) {
        // Lucene logs a harmless note about an optional JDK vector module; keep the output clean.
        LUCENE_LOG.setLevel(java.util.logging.Level.SEVERE);
        if (args.length > 0 && Cli.isCommand(args[0])) {
            System.exit(Cli.run(args));
        }
        SpringApplication.run(BugReproApplication.class, args);
    }
}
