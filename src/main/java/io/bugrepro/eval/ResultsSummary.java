package io.bugrepro.eval;

import com.fasterxml.jackson.databind.JsonNode;
import io.bugrepro.core.AttemptRecord;
import io.bugrepro.core.RunResult;
import io.bugrepro.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Builds every results table from eval/results/*: used by the Results page and `bugrepro eval table`. */
public final class ResultsSummary {

    private ResultsSummary() {}

    public static Map<String, Object> build(Path evalDir) {
        Path results = evalDir.resolve("results");
        List<Map<String, Object>> runs = new ArrayList<>();
        List<Map<String, Object>> bugs = new ArrayList<>();
        Map<String, Map<String, int[]>> retrieval = new TreeMap<>();      // mode -> [n, hit1, hit3, tokens]
        Map<String, Map<String, int[]>> retrievalByType = new TreeMap<>(); // type -> mode -> [n, hit3]
        if (Files.isDirectory(results)) {
            try (Stream<Path> dirs = Files.list(results)) {
                for (Path d : dirs.sorted().toList()) {
                    if (!Files.isDirectory(d)) continue;
                    if (d.getFileName().toString().startsWith("retrieval-")) readRetrieval(d, retrieval, retrievalByType);
                    else runs.add(summarize(d, bugs));
                }
            } catch (Exception ignored) {
                // empty
            }
        }
        List<Map<String, Object>> retrievalRows = new ArrayList<>();
        retrieval.forEach((mode, agg) -> {
            int[] a = agg.get("all");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mode", mode);
            row.put("bugs", a[0]);
            row.put("hit1", a[1]);
            row.put("hit3", a[2]);
            row.put("avgContextTokens", a[0] == 0 ? 0 : a[3] / a[0]);
            retrievalRows.add(row);
        });
        List<Map<String, Object>> byType = new ArrayList<>();
        retrievalByType.forEach((type, m) -> m.forEach((mode, a) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("reportType", type);
            row.put("mode", mode);
            row.put("bugs", a[0]);
            row.put("hit3", a[1]);
            byType.add(row);
        }));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runs", runs);
        out.put("retrieval", retrievalRows);
        out.put("retrievalByReportType", byType);
        out.put("bugs", bugs);
        return out;
    }

    private static Map<String, Object> summarize(Path dir, List<Map<String, Object>> bugs) {
        int n = 0, reproduced = 0, wrong = 0, notTriggered = 0, compile = 0, setup = 0, error = 0, claims = 0, validRejected = 0;
        long attemptsOnSuccess = 0, tokens = 0, millis = 0;
        int[] byAttempt = new int[6];
        Map<String, int[]> byType = new TreeMap<>();
        String model = null, mode = null;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                RunResult r = Json.read(Files.readString(f), RunResult.class);
                n++;
                model = r.model;
                mode = r.mode;
                String s = r.score == null ? "ERROR" : r.score;
                switch (s) {
                    case "REPRODUCED" -> reproduced++;
                    case "WRONG_REASON" -> wrong++;
                    case "NOT_TRIGGERED" -> notTriggered++;
                    case "COMPILE_ERROR" -> compile++;
                    case "SETUP_ERROR" -> setup++;
                    default -> error++;
                }
                if ("REPRODUCED".equals(r.verdict)) claims++;
                if (r.validButRejected) validRejected++;
                if ("REPRODUCED".equals(s)) {
                    attemptsOnSuccess += r.attempts.size();
                    if (r.attempts.size() < byAttempt.length) byAttempt[r.attempts.size()]++;
                }
                for (AttemptRecord a : r.attempts) tokens += a.inputTokens + a.outputTokens;
                millis += r.totalMillis;
                String type = r.reportType == null ? "UNKNOWN" : r.reportType;
                int[] t = byType.computeIfAbsent(type, k -> new int[2]);
                t[0]++;
                if ("REPRODUCED".equals(s)) t[1]++;
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("label", dir.getFileName().toString());
                b.put("bugId", r.bugId);
                b.put("title", r.issueTitle);
                b.put("reportType", type);
                b.put("score", s);
                b.put("attempts", r.attempts.size());
                b.put("validButRejected", r.validButRejected);
                b.put("runId", r.runId);
                bugs.add(b);
            }
        } catch (Exception ignored) {
            // partial
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("label", dir.getFileName().toString());
        row.put("model", model);
        row.put("mode", mode);
        row.put("bugs", n);
        row.put("reproduced", reproduced);
        row.put("wrongReason", wrong);
        row.put("notTriggered", notTriggered);
        row.put("compileError", compile);
        row.put("setupError", setup);
        row.put("error", error);
        row.put("inLoopClaims", claims);
        row.put("inLoopPrecision", claims == 0 ? null : Math.round(1000.0 * reproduced / claims) / 10.0);
        row.put("validButRejected", validRejected);
        row.put("avgAttemptsOnSuccess", reproduced == 0 ? null : Math.round(10.0 * attemptsOnSuccess / reproduced) / 10.0);
        row.put("avgTokens", n == 0 ? 0 : tokens / n);
        row.put("avgSeconds", n == 0 ? 0 : millis / n / 1000);
        List<Integer> succ = new ArrayList<>();
        for (int i = 1; i < byAttempt.length; i++) succ.add(byAttempt[i]);
        row.put("successByAttempt", succ);
        Map<String, Object> types = new LinkedHashMap<>();
        byType.forEach((k, v) -> types.put(k, Map.of("bugs", v[0], "reproduced", v[1])));
        row.put("byReportType", types);
        return row;
    }

    private static void readRetrieval(Path dir, Map<String, Map<String, int[]>> agg, Map<String, Map<String, int[]>> byType) {
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".json")).toList()) {
                JsonNode n = Json.MAPPER.readTree(Files.readString(f));
                if (n.has("error")) continue;
                String type = n.path("reportType").asText("UNKNOWN");
                n.path("modes").fields().forEachRemaining(e -> {
                    int[] a = agg.computeIfAbsent(e.getKey(), k -> new LinkedHashMap<>()).computeIfAbsent("all", k -> new int[4]);
                    a[0]++;
                    if (e.getValue().path("hit1").asBoolean()) a[1]++;
                    if (e.getValue().path("hit3").asBoolean()) a[2]++;
                    a[3] += e.getValue().path("contextTokens").asInt();
                    int[] t = byType.computeIfAbsent(type, k -> new TreeMap<>()).computeIfAbsent(e.getKey(), k -> new int[2]);
                    t[0]++;
                    if (e.getValue().path("hit3").asBoolean()) t[1]++;
                });
            }
        } catch (Exception ignored) {
            // partial
        }
    }

    /** Markdown tables for the README. */
    @SuppressWarnings("unchecked")
    public static String markdown(Map<String, Object> s) {
        StringBuilder sb = new StringBuilder("## Reproduction\n\n| Run | Bugs | Reproduced | In-loop precision | Valid but rejected | Avg attempts (success) | Tokens/bug | Time/bug |\n|---|---|---|---|---|---|---|---|\n");
        for (Map<String, Object> r : (List<Map<String, Object>>) s.get("runs")) {
            sb.append("| ").append(r.get("label")).append(" | ").append(r.get("bugs")).append(" | ")
                    .append(r.get("reproduced")).append(" | ").append(r.get("inLoopPrecision") == null ? "-" : r.get("inLoopPrecision") + "%")
                    .append(" | ").append(r.get("validButRejected")).append(" | ")
                    .append(r.get("avgAttemptsOnSuccess") == null ? "-" : r.get("avgAttemptsOnSuccess")).append(" | ")
                    .append(r.get("avgTokens")).append(" | ").append(r.get("avgSeconds")).append("s |\n");
        }
        sb.append("\n## Retrieval (fixed class found)\n\n| Retriever | Bugs | Top 1 | Top 3 | Avg context tokens |\n|---|---|---|---|---|\n");
        for (Map<String, Object> r : (List<Map<String, Object>>) s.get("retrieval")) {
            sb.append("| ").append(r.get("mode")).append(" | ").append(r.get("bugs")).append(" | ").append(r.get("hit1"))
                    .append(" | ").append(r.get("hit3")).append(" | ").append(r.get("avgContextTokens")).append(" |\n");
        }
        sb.append("\n## Retrieval by report type (top 3)\n\n| Report type | Retriever | Bugs | Top 3 |\n|---|---|---|---|\n");
        for (Map<String, Object> r : (List<Map<String, Object>>) s.get("retrievalByReportType")) {
            sb.append("| ").append(r.get("reportType")).append(" | ").append(r.get("mode")).append(" | ")
                    .append(r.get("bugs")).append(" | ").append(r.get("hit3")).append(" |\n");
        }
        return sb.toString();
    }
}
