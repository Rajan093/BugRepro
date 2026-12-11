package io.bugrepro.index;

import io.bugrepro.llm.EmbeddingModel;
import io.bugrepro.util.Text;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One embedding per production method, cached on disk. Cache key includes the embedding model,
 * so switching models rebuilds the index (vectors from different models can't be mixed).
 */
public final class EmbeddingIndex {

    private final EmbeddingModel model;
    private final Map<String, float[]> vectors;

    private EmbeddingIndex(EmbeddingModel model, Map<String, float[]> vectors) {
        this.model = model;
        this.vectors = vectors;
    }

    public static EmbeddingIndex build(CodeIndex index, EmbeddingModel model, Path cacheDir, String repoKey) {
        Path file = cacheDir.resolve("emb-" + Text.sha256(repoKey + "|" + model.id()).substring(0, 24) + ".bin");
        Map<String, float[]> cached = load(file);
        List<MethodNode> todo = new ArrayList<>();
        Map<String, float[]> vectors = new HashMap<>();
        for (MethodNode m : index.productionMethods()) {
            float[] v = cached.get(m.id);
            if (v != null) vectors.put(m.id, v);
            else todo.add(m);
        }
        if (!todo.isEmpty()) {
            List<String> texts = todo.stream().map(m -> model.documentPrefix() + docText(m)).toList();
            List<float[]> embs = model.embed(texts);
            for (int i = 0; i < todo.size(); i++) vectors.put(todo.get(i).id, embs.get(i));
            save(file, vectors);
        }
        return new EmbeddingIndex(model, vectors);
    }

    static String docText(MethodNode m) {
        return m.className + "." + m.name + ": " + String.join(" ", IdentifierSplitter.split(m.className))
                + " " + String.join(" ", IdentifierSplitter.split(m.name)) + ". " + m.javadoc + "\n"
                + Text.truncate(m.source, 900);
    }

    public List<Scored> search(String text, int k) {
        float[] q = model.embed(List.of(model.queryPrefix() + Text.truncate(text, 1400))).get(0);
        List<Scored> all = new ArrayList<>();
        for (Map.Entry<String, float[]> e : vectors.entrySet()) {
            float[] v = e.getValue();
            if (v.length != q.length) continue;
            double dot = 0;
            for (int i = 0; i < v.length; i++) dot += v[i] * q[i];
            all.add(new Scored(e.getKey(), dot));
        }
        all.sort(Comparator.comparingDouble(Scored::score).reversed());
        return all.subList(0, Math.min(k, all.size()));
    }

    private static Map<String, float[]> load(Path file) {
        Map<String, float[]> out = new HashMap<>();
        if (!Files.exists(file)) return out;
        try (InputStream in = Files.newInputStream(file); DataInputStream d = new DataInputStream(in)) {
            int n = d.readInt();
            for (int i = 0; i < n; i++) {
                String id = d.readUTF();
                float[] v = new float[d.readInt()];
                for (int j = 0; j < v.length; j++) v[j] = d.readFloat();
                out.put(id, v);
            }
        } catch (Exception e) {
            out.clear();
        }
        return out;
    }

    private static void save(Path file, Map<String, float[]> vectors) {
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream os = Files.newOutputStream(file); DataOutputStream d = new DataOutputStream(os)) {
                d.writeInt(vectors.size());
                for (Map.Entry<String, float[]> e : vectors.entrySet()) {
                    d.writeUTF(e.getKey());
                    d.writeInt(e.getValue().length);
                    for (float f : e.getValue()) d.writeFloat(f);
                }
            }
        } catch (Exception ignored) {
            // cache is best effort
        }
    }

    public static Comparator<Scored> byScore() { return Comparator.comparingDouble(Scored::score).reversed(); }
}
