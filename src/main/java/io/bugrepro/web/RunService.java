package io.bugrepro.web;

import io.bugrepro.core.AppContext;
import io.bugrepro.core.Pipeline;
import io.bugrepro.core.RunResult;
import io.bugrepro.util.Json;
import io.bugrepro.util.Text;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Queue (one run at a time) + live progress. Every event is stored, so a refreshed page replays it and reconnects.
 */
@Service
public class RunService {

    public record Submit(String repo, List<String> issues, String issueText, String model, String mode,
                         Integer attempts, Map<String, String> keys) {}

    private final AppContext app;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "bugrepro-run");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentLinkedDeque<String> queue = new ConcurrentLinkedDeque<>();
    private final Map<String, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public RunService(AppContext app) {
        this.app = app;
    }

    public static final int MAX_ATTEMPTS = 10;

    /** The user's attempt budget: 5 by default, 1 to MAX_ATTEMPTS. */
    static int attempts(Integer requested) {
        if (requested == null) return 5;
        if (requested < 1 || requested > MAX_ATTEMPTS) {
            throw new IllegalArgumentException("attempts must be between 1 and " + MAX_ATTEMPTS);
        }
        return requested;
    }

    public List<String> submit(Submit s) {
        if (s.repo() == null || s.repo().isBlank()) throw new IllegalArgumentException("repo is required");
        String repo = s.repo().trim();
        if (!app.repoAllowed(repo)) throw new IllegalArgumentException("this repo is not on the demo's allowlist");
        List<String> issues = new ArrayList<>();
        if (s.issues() != null) for (String i : s.issues()) if (i != null && !i.isBlank()) issues.add(i.trim());
        if (issues.isEmpty() && (s.issueText() == null || s.issueText().isBlank())) {
            throw new IllegalArgumentException("give at least one issue URL or paste the issue text");
        }
        List<String> ids = new ArrayList<>();
        List<String> items = issues.isEmpty() ? List.of("") : issues;
        for (String issue : items) {
            String id = Text.shortId();
            RunResult r = new RunResult();
            r.runId = id;
            r.repo = repo;
            r.issueUrl = issue.isEmpty() ? null : issue;
            r.issueTitle = issue.isEmpty() ? Text.truncate(s.issueText().strip().lines().findFirst().orElse("pasted issue"), 120) : issue;
            r.model = s.model();
            r.mode = s.mode() == null ? "agent" : s.mode();
            r.status = "QUEUED";
            r.createdAt = System.currentTimeMillis();
            app.store.save(r);
            Pipeline.RunRequest req = new Pipeline.RunRequest(id, repo, r.issueUrl, issue.isEmpty() ? s.issueText() : null,
                    s.model(), r.mode, attempts(s.attempts()), s.keys() == null ? Map.of() : s.keys());
            queue.add(id);
            publish(id, Map.of("type", "queued", "position", queue.size()));
            worker.submit(() -> execute(req, r));
            ids.add(id);
        }
        return ids;
    }

    private void execute(Pipeline.RunRequest req, RunResult queued) {
        queue.remove(req.runId());
        int pos = 1;
        for (String q : queue) publish(q, Map.of("type", "queued", "position", pos++));
        queued.status = "RUNNING";
        app.store.save(queued);
        publish(req.runId(), Map.of("type", "status", "status", "RUNNING"));
        RunResult r;
        try {
            r = app.pipeline.run(req, e -> publish(req.runId(), e));
        } catch (Exception e) {
            r = queued;
            r.status = "FAILED";
            r.verdict = "ERROR";
            r.reason = e.getMessage();
        }
        r.createdAt = queued.createdAt;
        app.store.save(r);
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("type", "result");
        done.put("status", r.status);
        done.put("verdict", r.verdict);
        done.put("reason", r.reason);
        publish(req.runId(), done);
        List<SseEmitter> list = emitters.remove(req.runId());
        if (list != null) list.forEach(SseEmitter::complete);
    }

    private void publish(String runId, Map<String, Object> event) {
        Map<String, Object> e = new LinkedHashMap<>(event);
        e.put("ts", System.currentTimeMillis());
        String json = Json.compact(e);
        app.store.appendEvent(runId, json);
        List<SseEmitter> list = emitters.get(runId);
        if (list == null) return;
        for (SseEmitter em : list) {
            try {
                em.send(SseEmitter.event().data(json, MediaType.APPLICATION_JSON));
            } catch (Exception ex) {
                list.remove(em);
            }
        }
    }

    /** Replays stored events, then streams live ones until the run ends. */
    public SseEmitter subscribe(String runId) {
        SseEmitter em = new SseEmitter(0L);
        RunResult r = app.store.get(runId);
        boolean finished = r == null || "DONE".equals(r.status) || "FAILED".equals(r.status);
        if (!finished) {
            emitters.computeIfAbsent(runId, k -> new CopyOnWriteArrayList<>()).add(em);
            em.onCompletion(() -> remove(runId, em));
            em.onTimeout(() -> remove(runId, em));
            em.onError(t -> remove(runId, em));
        }
        try {
            for (String json : app.store.events(runId)) em.send(SseEmitter.event().data(json, MediaType.APPLICATION_JSON));
            if (finished) em.complete();
        } catch (Exception e) {
            remove(runId, em);
        }
        return em;
    }

    private void remove(String runId, SseEmitter em) {
        List<SseEmitter> list = emitters.get(runId);
        if (list != null) list.remove(em);
    }

    public int queueLength() { return queue.size(); }
}
