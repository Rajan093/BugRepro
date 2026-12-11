package io.bugrepro.web;

import io.bugrepro.core.AppContext;
import io.bugrepro.eval.ResultsSummary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Read-only benchmark results. Benchmarks are started from the CLI only. */
@RestController
public class ResultsController {

    private final AppContext app;

    public ResultsController(AppContext app) {
        this.app = app;
    }

    @GetMapping("/api/results")
    public Map<String, Object> results() {
        return ResultsSummary.build(app.evalDir);
    }
}
