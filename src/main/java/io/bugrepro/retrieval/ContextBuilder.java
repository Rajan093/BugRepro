package io.bugrepro.retrieval;

import io.bugrepro.index.ClassNode;
import io.bugrepro.index.CodeIndex;
import io.bugrepro.index.MethodNode;
import io.bugrepro.sandbox.ProjectInfo;
import io.bugrepro.util.Text;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Assembles a {@link ContextPack} inside a token budget, most useful sections first. */
public final class ContextBuilder {

    private ContextBuilder() {}

    static ContextPack build(Clues clues, RetrievalResult r, CodeIndex index, ProjectInfo project, int budget) {
        ContextPack p = new ContextPack();
        p.junit = project == null ? "4" : project.junit();
        p.report = Text.truncate(((clues.title() == null ? "" : clues.title()) + "\n" + (clues.body() == null ? "" : clues.body())).strip(),
                Math.max(1500, budget));

        // Target class: where the generated test lives (same package, so package-private methods are reachable).
        MethodNode target = null;
        if (!r.entryPaths().isEmpty()) target = index.methods.get(r.entryPaths().get(0).entryId());
        if (target == null && !r.seeds().isEmpty()) target = index.methods.get(r.seeds().get(0));
        if (target != null) {
            ClassNode tc = outer(index, index.classes.get(target.classFqcn));
            p.targetPackage = target.pkg;
            p.targetClass = tc == null ? target.className : tc.simpleName;
        }

        // Call paths.
        StringBuilder path = new StringBuilder();
        for (RetrievalResult.EntryPath ep : r.entryPaths().subList(0, Math.min(2, r.entryPaths().size()))) {
            List<String> names = new ArrayList<>();
            for (String id : ep.chain()) names.add(index.methods.get(id).displayName());
            path.append(String.join("  ->  ", names)).append('\n');
        }
        p.path = path.toString().strip();
        if (!r.entryPaths().isEmpty()) p.entryHint = index.methods.get(r.entryPaths().get(0).entryId()).displayName();

        // Example test (with its fixture) and imports.
        Set<String> imports = new LinkedHashSet<>();
        StringBuilder ex = new StringBuilder();
        Set<String> fixtureShown = new LinkedHashSet<>();
        for (String tid : r.exampleTests()) {
            MethodNode t = index.methods.get(tid);
            ClassNode tc = index.classes.get(t.classFqcn);
            if (!ex.isEmpty() && tc != null && fixtureShown.add(tc.fqcn)) {
                ex.append("// ").append(tc.fqcn).append('\n');
                if (!tc.fixture.isBlank()) ex.append(Text.truncate(tc.fixture, 1500)).append("\n\n");
            }
            if (ex.isEmpty() && tc != null) {
                fixtureShown.add(tc.fqcn);
                imports.addAll(tc.imports);
                p.testCase = tc.extendsTestCase;
                if (t.file.contains("/src/test/java/") || t.file.startsWith("src/test/java/")) {
                    p.testRoot = t.file.substring(0, t.file.indexOf("src/test/java/") + "src/test/java".length());
                } else if (t.pkg != null && !t.pkg.isEmpty()) {
                    String pkgPath = t.pkg.replace('.', '/');
                    int at = t.file.indexOf(pkgPath);
                    if (at > 0) p.testRoot = t.file.substring(0, at - 1);
                }
                ex.append("// ").append(tc.fqcn).append('\n');
                if (!tc.fixture.isBlank()) ex.append(Text.truncate(tc.fixture, 1500)).append("\n\n");
            }
            ex.append(Text.firstLines(t.source, 45)).append("\n\n");
            if (Text.tokens(ex.toString()) > budget / 4) break;
        }
        p.example = ex.toString();

        // Suspect bodies within budget.
        StringBuilder sus = new StringBuilder();
        Set<String> shown = new LinkedHashSet<>();
        List<String> order = new ArrayList<>(r.seeds());
        for (RetrievalResult.EntryPath ep : r.entryPaths()) for (String id : ep.chain()) if (!order.contains(id)) order.add(id);
        int suspectBudget = budget / 2;
        for (String id : order) {
            MethodNode m = index.methods.get(id);
            if (m == null) continue;
            String block = methodBlock(m, 60);
            if (Text.tokens(sus.toString() + block) > suspectBudget && !shown.isEmpty()) break;
            sus.append(block);
            shown.add(id);
        }
        p.suspects = sus.toString();

        // Callable signatures of the classes involved.
        Set<String> classes = new LinkedHashSet<>();
        for (String id : shown) classes.add(index.methods.get(id).classFqcn);
        StringBuilder api = new StringBuilder();
        for (String fq : classes) {
            ClassNode c = index.classes.get(fq);
            if (c == null || c.inTestFile) continue;
            StringBuilder cs = new StringBuilder("// " + (c.isInterface ? "interface " : "class ") + c.fqcn + "\n");
            int n = 0;
            for (String mid : c.methodIds) {
                MethodNode m = index.methods.get(mid);
                if (!index.callableFromTest(m) || n++ > 30) continue;
                cs.append(m.signature).append(";\n");
            }
            if (Text.tokens(api.toString() + cs) > budget / 6 && !api.isEmpty()) break;
            api.append(cs).append('\n');
            // Only import what the test can see: a private nested class (e.g. Gson's TypeAdapters.FloatAdapter) or a
            // package-private class from another package would make every attempt fail to compile.
            if (!c.pkg.equals(p.targetPackage) && c.isPublic && !c.isPrivateNested) {
                imports.add("import " + importName(index, c) + ";");
            }
        }
        p.api = api.toString();

        // How to construct what those methods need: interfaces/abstract types -> implementations (test helpers first).
        Set<String> needed = new LinkedHashSet<>();
        for (String fq : classes) {
            ClassNode c = index.classes.get(fq);
            if (c == null) continue;
            for (String mid : c.methodIds) {
                MethodNode m = index.methods.get(mid);
                if (index.callableFromTest(m)) needed.addAll(m.paramTypes);
            }
        }
        for (RetrievalResult.EntryPath ep : r.entryPaths()) needed.addAll(index.methods.get(ep.entryId()).paramTypes);
        p.construction = constructionHints(index, needed);

        // Imports of the suspect classes' own files help with types used in signatures.
        for (String fq : classes) {
            ClassNode c = index.classes.get(fq);
            if (c == null) continue;
            for (String imp : c.imports) if (!imp.contains("*") && !imp.startsWith("import static")) imports.add(imp);
        }
        p.imports.addAll(imports);

        List<String> remaining = new ArrayList<>();
        for (String id : r.rankedMethods()) if (!shown.contains(id) && remaining.size() < 20) remaining.add(id);
        p.init(index, remaining, budget);
        return p;
    }

    /** For each project interface/abstract type, the concrete classes a test can instantiate. */
    public static String constructionHints(CodeIndex index, Set<String> typeNames) {
        StringBuilder sb = new StringBuilder();
        for (String raw : typeNames) {
            String t = raw.replace("...", "").replace("[]", "");
            for (ClassNode type : index.classesBySimpleName(t)) {
                if (!(type.isInterface || type.isAbstract)) continue;
                List<ClassNode> impls = new ArrayList<>();
                for (ClassNode c : index.classes.values()) {
                    if (!c.isInterface && !c.isAbstract && !c.isPrivateNested && c.superTypes.contains(type.simpleName)) impls.add(c);
                }
                impls.sort((a, b) -> Boolean.compare(!a.inTestFile, !b.inTestFile));
                sb.append("- ").append(type.simpleName).append(" is ").append(type.isInterface ? "an interface" : "abstract")
                        .append(" and cannot be created with new ").append(type.simpleName).append("(). ");
                if (impls.isEmpty()) {
                    sb.append("No implementation exists: use an anonymous class, new ").append(type.simpleName).append("() { ... }.\n");
                    continue;
                }
                sb.append("Use one of:\n");
                for (ClassNode impl : impls.subList(0, Math.min(3, impls.size()))) {
                    String ctor = impl.methodIds.stream().map(index.methods::get).filter(m -> m.isConstructor)
                            .map(m -> "(" + String.join(", ", m.paramTypes) + ")").findFirst().orElse("()");
                    sb.append("    new ").append(impl.simpleName).append(ctor)
                            .append(impl.inTestFile ? "   // existing test helper in package " + impl.pkg : "   // " + impl.fqcn)
                            .append('\n');
                    if (impl.inTestFile && !impl.source.isBlank()) {
                        sb.append("  Its full source (use only these members):\n").append(impl.source).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    static String methodBlock(MethodNode m, int maxLines) {
        return "// " + m.classFqcn + " (" + m.file + ", lines " + m.startLine + "-" + m.endLine + ")\n"
                + Text.firstLines(m.source, maxLines) + "\n\n";
    }

    private static ClassNode outer(CodeIndex index, ClassNode c) {
        ClassNode cur = c;
        while (cur != null && cur.isNested) {
            int dot = cur.fqcn.lastIndexOf('.');
            ClassNode o = dot > 0 ? index.classes.get(cur.fqcn.substring(0, dot)) : null;
            if (o == null) break;
            cur = o;
        }
        return cur;
    }

    private static String importName(CodeIndex index, ClassNode c) {
        return c.fqcn;
    }
}
