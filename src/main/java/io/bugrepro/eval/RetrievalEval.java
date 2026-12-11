package io.bugrepro.eval;

import io.bugrepro.core.AppContext;
import io.bugrepro.core.EventSink;
import io.bugrepro.core.ReproSession;
import io.bugrepro.github.Issue;
import io.bugrepro.retrieval.ClueExtractor;
import io.bugrepro.retrieval.Clues;
import io.bugrepro.retrieval.ContextPack;
import io.bugrepro.retrieval.RetrievalResult;
import io.bugrepro.retrieval.Retriever;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.sandbox.ProjectPreparer;
import io.bugrepro.sandbox.RunContainer;
import io.bugrepro.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Offline retrieval experiment (no test generation): does each retriever put the class the real fix changed
 * in its top 1 / top 3? Defects4J's "classes.modified" is the ground truth.
 */
public final class RetrievalEval {

    private final AppContext app;
    private final ProjectPreparer preparer = new ProjectPreparer();

    public RetrievalEval(AppContext app) {
        this.app = app;
    }

    public void runDefects4j(String pid, List<String> bids, boolean force, Consumer<String> out) {
        Path dir = app.evalDir.resolve("results").resolve("retrieval-" + pid.toLowerCase());
        ReportFetcher reports = new ReportFetcher(app.evalDir.resolve("reports"));
        for (String bid : bids) {
            String bugId = pid + "-" + bid;
            Path file = dir.resolve(bugId + ".json");
            if (!force && Files.exists(file)) {
                out.accept(bugId + ": already done, skipping");
                continue;
            }
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("bugId", bugId);
            try (RunContainer c = RunContainer.start("retr-" + bugId + "-" + System.currentTimeMillis())) {
                ProjectInfo buggy = preparer.prepareDefects4j(c, pid, bid + "b", "/work/repo");
                List<String> modified = preparer.defects4jList(c, bid + "b", "modified");
                TriggerTestRemover.remove(c, "/work/repo", buggy.testDirs().get(0),
                        preparer.defects4jList(c, bid + "b", "trigger"));
                String q = c.exec("defects4j query -p " + pid + " -q \"report.url\"", java.time.Duration.ofMinutes(2)).stdout();
                String url = null;
                for (String l : q.split("\n")) {
                    String[] p = l.split(",", 2);
                    if (p.length == 2 && p[0].trim().equals(bid)) url = p[1].trim().replace("\"", "");
                }
                Issue issue = reports.fetch(bugId, url);
                ReproSession.Indexed ix = app.session.index(c, buggy, EventSink.NONE);
                try {
                    Clues clues = ClueExtractor.extract(issue.title(), issue.body());
                    Retriever retriever = new Retriever(ix.index(), ix.bm25(), ix.embeddings(), app.providers.helperModel());
                    Map<String, Object> modes = new LinkedHashMap<>();
                    String reportType = null;
                    for (Retriever.Mode mode : Retriever.Mode.values()) {
                        if (ix.embeddings() == null && mode.name().startsWith("EMBEDDING")) continue;
                        RetrievalResult r = retriever.retrieve(clues, mode);
                        reportType = r.reportType().name();
                        int rank = -1;
                        for (int i = 0; i < r.rankedClasses().size(); i++) {
                            if (modified.contains(r.rankedClasses().get(i))) {
                                rank = i + 1;
                                break;
                            }
                        }
                        ContextPack pack = ContextPack.build(clues, r, ix.index(), buggy, 8000);
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("rank", rank);
                        m.put("hit1", rank == 1);
                        m.put("hit3", rank >= 1 && rank <= 3);
                        m.put("contextTokens", pack.tokens());
                        m.put("topClasses", r.rankedClasses().stream().limit(5).toList());
                        modes.put(mode.name(), m);
                    }
                    rec.put("reportType", reportType);
                    rec.put("modified", modified);
                    rec.put("modes", modes);
                } finally {
                    ix.cleanup();
                }
            } catch (Exception e) {
                rec.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            try {
                Files.createDirectories(dir);
                Files.writeString(file, Json.write(rec));
            } catch (Exception e) {
                out.accept("could not write " + file);
            }
            out.accept(bugId + ": " + summary(rec));
        }
    }

    @SuppressWarnings("unchecked")
    private static String summary(Map<String, Object> rec) {
        if (rec.containsKey("error")) return "ERROR " + rec.get("error");
        StringBuilder sb = new StringBuilder(String.valueOf(rec.get("reportType")));
        ((Map<String, Object>) rec.get("modes")).forEach((k, v) -> sb.append(" | ").append(k).append(" rank ")
                .append(((Map<String, Object>) v).get("rank")));
        return sb.toString();
    }
}
