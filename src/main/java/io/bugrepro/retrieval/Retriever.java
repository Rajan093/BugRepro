package io.bugrepro.retrieval;

import io.bugrepro.index.Bm25Index;
import io.bugrepro.index.ClassNode;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.index.EmbeddingIndex;
import io.bugrepro.index.MethodNode;
import io.bugrepro.index.Scored;
import io.bugrepro.llm.ChatMessage;
import io.bugrepro.llm.ChatModel;
import io.bugrepro.llm.ChatOptions;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Code-graph RAG: several signals find seed methods, reciprocal rank fusion merges them,
 * then a directed graph walk finds how a test can reach the seeds and which existing tests show how.
 */
public final class Retriever {

    public enum Mode { HYBRID_GRAPH, BM25_ONLY, EMBEDDING_ONLY, EMBEDDING_TOP1_NEIGHBOURS }

    private static final int RRF_K = 60;
    private static final int SEEDS = 5;

    private final CodeIndex index;
    private final Bm25Index bm25;
    private final EmbeddingIndex embeddings;   // may be null
    private final ChatModel helper;            // may be null

    public Retriever(CodeIndex index, Bm25Index bm25, EmbeddingIndex embeddings, ChatModel helper) {
        this.index = index;
        this.bm25 = bm25;
        this.embeddings = embeddings;
        this.helper = helper;
    }

    public RetrievalResult retrieve(Clues clues, Mode mode) {
        String query = clues.fullText();
        Map<String, List<String>> signals = new LinkedHashMap<>();
        List<String> stack = stackSignal(clues);
        List<String> names = nameSignal(clues, query);
        ReportType type = !stack.isEmpty() ? ReportType.STACK_TRACE
                : !names.isEmpty() ? ReportType.NAMES_CODE : ReportType.NATURAL_LANGUAGE;
        List<String> bm = ids(bm25.search(query, "prod", 30));
        List<String> emb = embeddings == null ? List.of() : safeEmbed(query);
        signals.put("stack", top(stack));
        signals.put("names", top(names));
        signals.put("bm25", top(bm));
        signals.put("embeddings", top(emb));

        List<String> ranked;
        boolean repoMap = false;
        switch (mode) {
            case BM25_ONLY -> ranked = bm;
            case EMBEDDING_ONLY -> ranked = emb;
            case EMBEDDING_TOP1_NEIGHBOURS -> ranked = top1WithNeighbours(emb);
            default -> {
                List<String> map = List.of();
                double topBm = bm25.search(query, "prod", 1).stream().mapToDouble(Scored::score).findFirst().orElse(0);
                if (stack.isEmpty() && names.isEmpty() && topBm < 8 && helper != null) {
                    map = repoMapSignal(query);
                    repoMap = !map.isEmpty();
                    signals.put("repoMap", top(map));
                }
                Map<String, Double> fused = new HashMap<>();
                fuse(fused, stack, 2.0);
                fuse(fused, names, 1.5);
                fuse(fused, bm, 1.0);
                fuse(fused, emb, 1.0);
                fuse(fused, map, 1.0);
                ranked = propagate(fused);
            }
        }
        ranked = ranked.stream().filter(id -> index.methods.containsKey(id) && !index.methods.get(id).inTestFile).toList();
        List<String> seeds = ranked.subList(0, Math.min(SEEDS, ranked.size()));
        List<RetrievalResult.EntryPath> paths = mode == Mode.HYBRID_GRAPH ? entryPaths(seeds) : simplePaths(seeds);
        List<String> examples = exampleTests(seeds, paths, query, mode == Mode.HYBRID_GRAPH);
        return new RetrievalResult(seeds, ranked, classesOf(ranked), paths, examples, signals, type, repoMap);
    }

    private List<String> safeEmbed(String query) {
        try {
            return ids(embeddings.search(query, 30));
        } catch (Exception e) {
            return List.of();
        }
    }

    // ---- signals ----

    private List<String> stackSignal(Clues clues) {
        List<String> out = new ArrayList<>();
        for (String f : clues.frames()) {
            String cls = f.substring(0, f.indexOf('#')).replace('$', '.');
            String method = f.substring(f.indexOf('#') + 1, f.indexOf(':'));
            int line = Integer.parseInt(f.substring(f.indexOf(':') + 1));
            ClassNode c = index.classes.get(cls);
            if (c == null) continue;
            String best = null;
            for (String id : c.methodIds) {
                MethodNode m = index.methods.get(id);
                boolean nameOk = m.name.equals(method) || (method.equals("<init>") && m.isConstructor);
                if (!nameOk) continue;
                if (best == null || (line >= m.startLine && line <= m.endLine)) best = id;
            }
            if (best != null && !out.contains(best) && !index.methods.get(best).inTestFile) out.add(best);
        }
        return out;
    }

    private List<String> nameSignal(Clues clues, String query) {
        Set<String> out = new LinkedHashSet<>();
        Map<String, Double> bmScores = new HashMap<>();
        for (Scored s : bm25.search(query, "prod", 200)) bmScores.put(s.id(), s.score());
        for (String n : clues.codeNames()) {
            if (n.contains(".")) {
                String cls = n.substring(0, n.indexOf('.'));
                String meth = n.substring(n.indexOf('.') + 1);
                for (ClassNode c : index.classesBySimpleName(cls)) {
                    for (String id : c.methodIds) if (index.methods.get(id).name.equals(meth)) out.add(id);
                }
            }
        }
        for (String n : clues.codeNames()) {
            if (n.contains(".")) continue;
            for (String id : index.methodsNamed(n)) if (!index.methods.get(id).inTestFile) out.add(id);
        }
        for (String n : clues.codeNames()) {
            if (n.contains(".")) continue;
            for (ClassNode c : index.classesBySimpleName(n)) {
                if (c.inTestFile) continue;
                c.methodIds.stream()
                        .sorted(Comparator.comparingDouble(id -> -bmScores.getOrDefault(id, 0.0)))
                        .limit(5).forEach(out::add);
            }
        }
        return new ArrayList<>(out);
    }

    /** Asks the helper model to pick classes from a one-line-per-class map, for reports that name no code. */
    private List<String> repoMapSignal(String query) {
        List<ClassNode> prod = index.classes.values().stream().filter(c -> !c.inTestFile && !c.isNested).limit(120).toList();
        if (prod.isEmpty()) return List.of();
        StringBuilder map = new StringBuilder();
        for (ClassNode c : prod) {
            map.append("- ").append(c.simpleName);
            if (!c.javadoc.isBlank()) map.append(": ").append(c.javadoc);
            map.append('\n');
        }
        String prompt = "A user reported this bug:\n<report>\n" + io.bugrepro.util.Text.truncate(query, 3000)
                + "\n</report>\n\nThese are the classes in the project:\n" + map
                + "\nWhich 2 classes are most likely involved? Answer with the two class names only, comma-separated.";
        try {
            String reply = helper.chat(List.of(ChatMessage.user(prompt)), new ChatOptions(60, 0.0)).text();
            Map<String, Double> bmScores = new HashMap<>();
            for (Scored s : bm25.search(query, "prod", 300)) bmScores.put(s.id(), s.score());
            List<String> out = new ArrayList<>();
            for (ClassNode c : prod) {
                if (reply.matches("(?s).*\\b" + c.simpleName + "\\b.*")) {
                    c.methodIds.stream().sorted(Comparator.comparingDouble(id -> -bmScores.getOrDefault(id, 0.0)))
                            .limit(4).forEach(out::add);
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    // ---- fusion and graph ----

    private static void fuse(Map<String, Double> fused, List<String> ranked, double weight) {
        for (int i = 0; i < ranked.size(); i++) fused.merge(ranked.get(i), weight / (RRF_K + i + 1), Double::sum);
    }

    /** Spreads each fused score 2 steps along the graph (halving each step); nodes near several seeds rise. */
    private List<String> propagate(Map<String, Double> fused) {
        Map<String, Double> score = new HashMap<>(fused);
        List<Map.Entry<String, Double>> top = fused.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(15).toList();
        for (Map.Entry<String, Double> s : top) {
            Map<String, Integer> dist = neighbourhood(s.getKey(), 2);
            for (Map.Entry<String, Integer> d : dist.entrySet()) {
                if (d.getValue() == 0) continue;
                score.merge(d.getKey(), s.getValue() * Math.pow(0.5, d.getValue()) * 0.5, Double::sum);
            }
        }
        return score.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .map(Map.Entry::getKey).toList();
    }

    private Map<String, Integer> neighbourhood(String start, int maxDepth) {
        Map<String, Integer> dist = new HashMap<>();
        Deque<String> q = new ArrayDeque<>(List.of(start));
        dist.put(start, 0);
        while (!q.isEmpty()) {
            String cur = q.poll();
            int d = dist.get(cur);
            if (d >= maxDepth || (d > 0 && index.isHub(cur))) continue;
            Set<String> next = new LinkedHashSet<>(index.callersOf(cur));
            next.addAll(index.calleesOf(cur));
            for (String n : next) {
                MethodNode m = index.methods.get(n);
                if (m == null || m.inTestFile || dist.containsKey(n)) continue;
                dist.put(n, d + 1);
                q.add(n);
            }
        }
        return dist;
    }

    private List<String> top1WithNeighbours(List<String> emb) {
        if (emb.isEmpty()) return List.of();
        String top = emb.get(0);
        List<String> out = new ArrayList<>(List.of(top));
        Set<String> nb = new LinkedHashSet<>(index.callersOf(top));
        nb.addAll(index.calleesOf(top));
        for (String n : nb) if (!out.contains(n)) out.add(n);
        return out;
    }

    /** Walks callers upward from each seed until reaching a method a test can call. */
    private List<RetrievalResult.EntryPath> entryPaths(List<String> seeds) {
        List<RetrievalResult.EntryPath> out = new ArrayList<>();
        Set<String> seenEntries = new HashSet<>();
        for (String seed : seeds.subList(0, Math.min(3, seeds.size()))) {
            Map<String, String> parent = new HashMap<>();
            Deque<String> q = new ArrayDeque<>(List.of(seed));
            parent.put(seed, null);
            String found = null;
            int expanded = 0;
            while (!q.isEmpty() && expanded++ < 400) {
                String cur = q.poll();
                MethodNode m = index.methods.get(cur);
                if (m != null && index.callableFromTest(m)) {
                    found = cur;
                    break;
                }
                for (String caller : index.callersOf(cur)) {
                    MethodNode cm = index.methods.get(caller);
                    if (cm == null || cm.inTestFile || parent.containsKey(caller)) continue;
                    parent.put(caller, cur);
                    q.add(caller);
                }
            }
            if (found == null || !seenEntries.add(found)) continue;
            List<String> chain = new ArrayList<>();
            for (String n = found; n != null; n = parent.get(n)) chain.add(n);
            out.add(new RetrievalResult.EntryPath(found, chain));
        }
        out.sort(Comparator.comparingInt(p -> -testCallers(p.entryId()).size()));
        return out;
    }

    private List<RetrievalResult.EntryPath> simplePaths(List<String> seeds) {
        List<RetrievalResult.EntryPath> out = new ArrayList<>();
        for (String s : seeds) {
            MethodNode m = index.methods.get(s);
            if (m != null && index.callableFromTest(m)) out.add(new RetrievalResult.EntryPath(s, List.of(s)));
        }
        return out;
    }

    private List<String> testCallers(String id) {
        return index.callersOf(id).stream().filter(c -> index.methods.containsKey(c) && index.methods.get(c).isTest).toList();
    }

    /** Existing tests that call the entry points or seeds; falls back to keyword search over test methods. */
    private List<String> exampleTests(List<String> seeds, List<RetrievalResult.EntryPath> paths, String query, boolean useGraph) {
        Map<String, Double> score = new HashMap<>();
        if (useGraph) {
            Set<String> targets = new LinkedHashSet<>();
            paths.forEach(p -> targets.addAll(p.chain()));
            targets.addAll(seeds);
            for (String t : targets) {
                for (String tc : testCallers(t)) score.merge(tc, t.equals(paths.isEmpty() ? "" : paths.get(0).entryId()) ? 3.0 : 1.0, Double::sum);
            }
        }
        List<Scored> bmTests = bm25.search(query, "test", 20);
        for (int i = 0; i < bmTests.size(); i++) score.merge(bmTests.get(i).id(), 1.0 / (i + 2), Double::sum);
        if (score.isEmpty() && !paths.isEmpty()) {
            String cls = index.methods.get(paths.get(0).entryId()).className + "Test";
            for (ClassNode c : index.classesBySimpleName(cls)) {
                for (String id : c.methodIds) if (index.methods.get(id).isTest) score.put(id, 0.1);
            }
        }
        return score.entrySet().stream()
                .sorted(Comparator.comparingDouble((Map.Entry<String, Double> e) -> -adjust(e)))
                .map(Map.Entry::getKey).limit(2).toList();
    }

    /** Prefer short, plain unit tests over ones that boot a whole framework. */
    private double adjust(Map.Entry<String, Double> e) {
        MethodNode m = index.methods.get(e.getKey());
        ClassNode c = index.classes.get(m.classFqcn);
        double s = e.getValue();
        if (c != null && c.heavyTestSetup) s *= 0.2;
        if (m.lines() > 40) s *= 0.6;
        return s;
    }

    private List<String> classesOf(List<String> ranked) {
        Set<String> out = new LinkedHashSet<>();
        for (String id : ranked) {
            MethodNode m = index.methods.get(id);
            if (m != null) out.add(topLevel(m.classFqcn));
        }
        return new ArrayList<>(out);
    }

    /** Outer class for nested classes, since Defects4J lists modified top-level classes. */
    private String topLevel(String fqcn) {
        ClassNode c = index.classes.get(fqcn);
        while (c != null && c.isNested) {
            int dot = c.fqcn.lastIndexOf('.');
            if (dot < 0) break;
            ClassNode outer = index.classes.get(c.fqcn.substring(0, dot));
            if (outer == null) break;
            c = outer;
        }
        return c == null ? fqcn : c.fqcn;
    }

    private static List<String> ids(List<Scored> s) { return s.stream().map(Scored::id).toList(); }

    private static List<String> top(List<String> l) { return l.subList(0, Math.min(5, l.size())); }
}
