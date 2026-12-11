package io.bugrepro.web;

import io.bugrepro.core.AppContext;
import io.bugrepro.core.RunResult;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/runs")
public class RunController {

    private final AppContext app;
    private final RunService runs;

    public RunController(AppContext app, RunService runs) {
        this.app = app;
        this.runs = runs;
    }

    @PostMapping
    public Map<String, Object> submit(@RequestBody RunService.Submit s) {
        return Map.of("ids", runs.submit(s));
    }

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(defaultValue = "100") int limit,
                                          @RequestParam(defaultValue = "false") boolean benchmarks) {
        return app.store.list(Math.min(limit, 500), benchmarks);
    }

    @GetMapping("/{id}")
    public ResponseEntity<RunResult> get(@PathVariable String id) {
        RunResult r = app.store.get(id);
        return r == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(r);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable String id) {
        if (app.demoMode) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "deleting is off in the public demo"));
        RunResult r = app.store.get(id);
        if (r == null) return ResponseEntity.notFound().build();
        if (r.setName != null) return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "benchmark runs can't be deleted here"));
        if ("QUEUED".equals(r.status) || "RUNNING".equals(r.status)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "this run hasn't finished yet"));
        }
        return app.store.delete(id) ? ResponseEntity.ok(Map.of("deleted", 1)) : ResponseEntity.notFound().build();
    }

    @DeleteMapping
    public ResponseEntity<Map<String, Object>> deleteAll() {
        if (app.demoMode) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "deleting is off in the public demo"));
        return ResponseEntity.ok(Map.of("deleted", app.store.deleteFinished()));
    }

    @GetMapping(path = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable String id) {
        return runs.subscribe(id);
    }

    @GetMapping("/{id}/test.java")
    public ResponseEntity<String> test(@PathVariable String id) {
        RunResult r = app.store.get(id);
        if (r == null || r.testCode == null) return ResponseEntity.notFound().build();
        String name = r.testPath.substring(r.testPath.lastIndexOf('/') + 1);
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"").body(r.testCode);
    }

    @GetMapping("/{id}/repro.patch")
    public ResponseEntity<String> patch(@PathVariable String id) {
        RunResult r = app.store.get(id);
        if (r == null || r.patch == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"repro.patch\"").body(r.patch);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
    }
}
