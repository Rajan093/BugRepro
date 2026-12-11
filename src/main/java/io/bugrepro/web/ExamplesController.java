package io.bugrepro.web;

import io.bugrepro.core.AppContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;

/** Serves the bundled demo issues so the UI can prefill them. */
@RestController
public class ExamplesController {

    private final AppContext app;

    public ExamplesController(AppContext app) {
        this.app = app;
    }

    @GetMapping("/api/examples/{name}/issues/{file}")
    public ResponseEntity<String> issue(@PathVariable String name, @PathVariable String file) throws Exception {
        Path p = app.examplesDir.resolve(name).resolve("issues").resolve(file).normalize();
        if (!p.startsWith(app.examplesDir) || !file.endsWith(".md") || !Files.isRegularFile(p)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Files.readString(p));
    }
}
