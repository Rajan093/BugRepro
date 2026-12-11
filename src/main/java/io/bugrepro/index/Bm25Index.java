package io.bugrepro.index;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.en.EnglishAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * BM25 keyword search over methods (one document per method), via Lucene.
 * Code names are split into words and stemmed, so "header names keep their quote marks" finds buildHeaderMap.
 */
public final class Bm25Index {

    /** Field weights: name words count most, then error-message strings, then docs/comments, then body words. */
    private static final Map<String, Float> FIELDS = Map.of("name", 3.0f, "strings", 2.0f, "doc", 1.0f, "body", 0.4f);

    private final Analyzer analyzer = new EnglishAnalyzer();
    private final IndexSearcher searcher;
    private final DirectoryReader reader;

    public Bm25Index(CodeIndex index) {
        try {
            ByteBuffersDirectory dir = new ByteBuffersDirectory();
            try (IndexWriter w = new IndexWriter(dir, new IndexWriterConfig(analyzer))) {
                for (MethodNode m : index.methods.values()) {
                    Document d = new Document();
                    d.add(new StringField("id", m.id, Field.Store.YES));
                    d.add(new StringField("kind", m.isTest ? "test" : (m.inTestFile ? "testhelper" : "prod"), Field.Store.NO));
                    ClassNode c = index.classes.get(m.classFqcn);
                    String nameText = m.className + " " + (m.isConstructor ? m.className : m.name)
                            + " " + String.join(" ", m.paramTypes);
                    d.add(new TextField("name", IdentifierSplitter.expand(nameText), Field.Store.NO));
                    d.add(new TextField("strings", IdentifierSplitter.expand(String.join(" ", m.strings)), Field.Store.NO));
                    d.add(new TextField("doc", IdentifierSplitter.expand(m.javadoc + " " + m.comments
                            + " " + (c == null ? "" : c.javadoc)), Field.Store.NO));
                    d.add(new TextField("body", IdentifierSplitter.expand(m.source), Field.Store.NO));
                    w.addDocument(d);
                }
            }
            reader = DirectoryReader.open(dir);
            searcher = new IndexSearcher(reader);
        } catch (Exception e) {
            throw new IllegalStateException("could not build BM25 index: " + e.getMessage(), e);
        }
    }

    /** kind: "prod" for production methods, "test" for test methods. */
    public List<Scored> search(String text, String kind, int k) {
        Set<String> terms = analyze(IdentifierSplitter.expandQuery(text));
        if (terms.isEmpty()) return List.of();
        BooleanQuery.Builder should = new BooleanQuery.Builder();
        int n = 0;
        for (String t : terms) {
            if (n++ > 200) break;
            for (Map.Entry<String, Float> f : FIELDS.entrySet()) {
                should.add(new BoostQuery(new TermQuery(new Term(f.getKey(), t)), f.getValue()), BooleanClause.Occur.SHOULD);
            }
        }
        BooleanQuery q = new BooleanQuery.Builder()
                .add(should.build(), BooleanClause.Occur.MUST)
                .add(new TermQuery(new Term("kind", kind)), BooleanClause.Occur.FILTER)
                .build();
        try {
            List<Scored> out = new ArrayList<>();
            for (ScoreDoc sd : searcher.search(q, k).scoreDocs) {
                out.add(new Scored(searcher.storedFields().document(sd.doc).get("id"), sd.score));
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    private Set<String> analyze(String text) {
        Set<String> out = new LinkedHashSet<>();
        try (TokenStream ts = analyzer.tokenStream("name", text)) {
            CharTermAttribute attr = ts.addAttribute(CharTermAttribute.class);
            ts.reset();
            while (ts.incrementToken()) {
                String t = attr.toString();
                if (t.length() > 1) out.add(t);
            }
            ts.end();
        } catch (Exception ignored) {
            // empty query
        }
        return out;
    }
}
