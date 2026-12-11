package io.bugrepro.index;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.AccessSpecifier;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Symbol table + code graph built with JavaParser (no LLM).
 * Nodes are methods; edges are calls (stored both directions), including "interface method -> implementation".
 */
public final class CodeIndex {

    /** A source root copied out of the sandbox. */
    public record SourceRoot(Path local, String repoRelative, boolean test) {}

    private static final Set<String> HUB_NAMES = Set.of("toString", "equals", "hashCode", "valueOf", "values");
    private static final Set<String> HEAVY_TEST = Set.of("SpringBootTest", "DataJpaTest", "WebMvcTest",
            "Testcontainers", "SpringJUnitConfig", "ContextConfiguration", "AutoConfigureMockMvc", "DataMongoTest");
    private static final int MAX_FILES_FOR_RESOLUTION = 2500;

    public final Map<String, MethodNode> methods = new LinkedHashMap<>();
    public final Map<String, ClassNode> classes = new LinkedHashMap<>();
    private final Map<String, Set<String>> callees = new HashMap<>();
    private final Map<String, Set<String>> callers = new HashMap<>();
    private final Map<String, List<String>> byClassAndName = new HashMap<>();
    private final Map<String, List<String>> byName = new HashMap<>();
    private final Map<String, List<ClassNode>> classesBySimple = new HashMap<>();
    private int edgeCount;

    private CodeIndex() {}

    public static CodeIndex build(List<SourceRoot> roots) {
        CodeIndex idx = new CodeIndex();
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver());
        for (SourceRoot r : roots) {
            if (Files.isDirectory(r.local())) solver.add(new JavaParserTypeSolver(r.local()));
        }
        ParserConfiguration cfg = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
                .setSymbolResolver(new JavaSymbolSolver(solver));
        JavaParser parser = new JavaParser(cfg);

        Map<String, CallableDeclaration<?>> decls = new HashMap<>();
        int files = 0;
        for (SourceRoot root : roots) {
            if (!Files.isDirectory(root.local())) continue;
            List<Path> javaFiles;
            try (Stream<Path> s = Files.walk(root.local())) {
                javaFiles = s.filter(p -> p.toString().endsWith(".java") && !p.endsWith("module-info.java")
                        && !p.endsWith("package-info.java")).toList();
            } catch (IOException e) {
                continue;
            }
            for (Path f : javaFiles) {
                try {
                    if (Files.size(f) > 400_000) continue;
                    String text = Files.readString(f);
                    ParseResult<CompilationUnit> pr = parser.parse(text);
                    if (pr.getResult().isEmpty()) continue;
                    String rel = (root.repoRelative().isEmpty() ? "" : root.repoRelative() + "/")
                            + root.local().relativize(f).toString().replace('\\', '/');
                    idx.addCompilationUnit(pr.getResult().get(), text.lines().toList(), rel, root.test(), decls);
                    files++;
                } catch (Exception | StackOverflowError e) {
                    // skip unparsable file
                }
            }
        }
        idx.buildLookups();
        boolean resolve = files <= MAX_FILES_FOR_RESOLUTION;
        for (Map.Entry<String, CallableDeclaration<?>> e : decls.entrySet()) {
            idx.addCalls(e.getKey(), e.getValue(), resolve);
        }
        idx.addImplementationEdges();
        return idx;
    }

    private void addCompilationUnit(CompilationUnit cu, List<String> lines, String file, boolean test,
                                    Map<String, CallableDeclaration<?>> decls) {
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        List<String> imports = cu.getImports().stream().map(ImportDeclaration::toString)
                .map(String::trim).toList();
        for (TypeDeclaration<?> td : cu.findAll(TypeDeclaration.class)) {
            ClassNode c = new ClassNode();
            c.simpleName = td.getNameAsString();
            c.fqcn = td.getFullyQualifiedName().orElse(pkg.isEmpty() ? c.simpleName : pkg + "." + c.simpleName);
            c.pkg = pkg;
            c.file = file;
            c.inTestFile = test;
            c.isNested = td.isNestedType();
            c.isPublic = td.isPublic();
            c.isPrivateNested = c.isNested && td.isPrivate();
            c.imports.addAll(imports);
            c.javadoc = td.getJavadocComment().map(j -> firstSentence(j.parse().getDescription().toText())).orElse("");
            if (td instanceof ClassOrInterfaceDeclaration ci) {
                c.isInterface = ci.isInterface();
                c.isAbstract = ci.isAbstract();
                ci.getExtendedTypes().forEach(t -> c.superTypes.add(t.getNameAsString()));
                ci.getImplementedTypes().forEach(t -> c.superTypes.add(t.getNameAsString()));
            } else if (td instanceof EnumDeclaration ed) {
                ed.getImplementedTypes().forEach(t -> c.superTypes.add(t.getNameAsString()));
            } else if (td instanceof RecordDeclaration rd) {
                rd.getImplementedTypes().forEach(t -> c.superTypes.add(t.getNameAsString()));
            }
            c.extendsTestCase = c.superTypes.contains("TestCase");
            if (test) {
                String src = slice(lines, td);
                if (src.lines().count() <= 40) c.source = src;
            }
            c.heavyTestSetup = td.getAnnotations().stream().anyMatch(a -> HEAVY_TEST.contains(a.getNameAsString()));
            StringBuilder fixture = new StringBuilder();
            for (BodyDeclaration<?> member : td.getMembers()) {
                if (member instanceof CallableDeclaration<?> cd) {
                    MethodNode m = toNode(cd, c, lines, file, test);
                    if (methods.containsKey(m.id)) continue;
                    methods.put(m.id, m);
                    c.methodIds.add(m.id);
                    decls.put(m.id, cd);
                    if (test && isSetup(cd)) fixture.append(m.source).append("\n\n");
                } else if (test && member instanceof FieldDeclaration fd) {
                    fixture.append(slice(lines, fd)).append('\n');
                }
            }
            c.fixture = fixture.length() > 3000 ? fixture.substring(0, 3000) : fixture.toString();
            classes.putIfAbsent(c.fqcn, c);
        }
    }

    private MethodNode toNode(CallableDeclaration<?> cd, ClassNode c, List<String> lines, String file, boolean test) {
        MethodNode m = new MethodNode();
        m.isConstructor = cd instanceof ConstructorDeclaration;
        m.name = m.isConstructor ? "<init>" : cd.getNameAsString();
        m.classFqcn = c.fqcn;
        m.className = c.simpleName;
        m.pkg = c.pkg;
        m.paramTypes = cd.getParameters().stream().map(CodeIndex::simpleType).toList();
        m.id = c.fqcn + "#" + m.name + "(" + String.join(",", m.paramTypes) + ")";
        m.signature = cd.getDeclarationAsString(true, true, true);
        AccessSpecifier as = cd.getAccessSpecifier();
        m.visibility = switch (as) {
            case PUBLIC -> MethodNode.Visibility.PUBLIC;
            case PROTECTED -> MethodNode.Visibility.PROTECTED;
            case PRIVATE -> MethodNode.Visibility.PRIVATE;
            default -> c.isInterface ? MethodNode.Visibility.PUBLIC : MethodNode.Visibility.PACKAGE;
        };
        m.isStatic = cd.hasModifier(Modifier.Keyword.STATIC);
        m.isAbstract = cd.hasModifier(Modifier.Keyword.ABSTRACT)
                || (c.isInterface && cd instanceof MethodDeclaration md && md.getBody().isEmpty());
        m.inTestFile = test;
        m.isTest = test && isTestMethod(cd, c);
        m.file = file;
        m.startLine = cd.getBegin().map(p -> p.line).orElse(0);
        m.endLine = cd.getEnd().map(p -> p.line).orElse(m.startLine);
        m.javadoc = cd.getJavadocComment().map(j -> j.parse().getDescription().toText()).orElse("");
        m.source = slice(lines, cd);
        m.strings = cd.findAll(StringLiteralExpr.class).stream().map(StringLiteralExpr::getValue).limit(20).toList();
        StringBuilder com = new StringBuilder();
        for (Comment cm : cd.getAllContainedComments()) com.append(cm.getContent()).append(' ');
        m.comments = com.toString();
        return m;
    }

    private static boolean isTestMethod(CallableDeclaration<?> cd, ClassNode c) {
        if (!(cd instanceof MethodDeclaration md)) return false;
        boolean annotated = md.getAnnotations().stream().anyMatch(a -> {
            String n = a.getNameAsString();
            return n.equals("Test") || n.endsWith(".Test") || n.equals("ParameterizedTest") || n.equals("RepeatedTest");
        });
        return annotated || (md.getNameAsString().startsWith("test") && md.getParameters().isEmpty()
                && md.isPublic() && !md.isStatic());
    }

    private static boolean isSetup(CallableDeclaration<?> cd) {
        if (cd instanceof ConstructorDeclaration) return false;
        String n = cd.getNameAsString();
        if (n.equals("setUp") || n.equals("setup")) return true;
        return cd instanceof NodeWithAnnotations<?> na && na.getAnnotations().stream().anyMatch(a -> {
            String an = a.getNameAsString();
            return an.equals("Before") || an.equals("BeforeEach") || an.equals("BeforeClass") || an.equals("BeforeAll");
        });
    }

    private static String simpleType(Parameter p) {
        String t = p.getType().asString();
        int lt = t.indexOf('<');
        if (lt >= 0) t = t.substring(0, lt);
        int dot = t.lastIndexOf('.');
        if (dot >= 0) t = t.substring(dot + 1);
        return t + (p.isVarArgs() ? "..." : "");
    }

    private static String slice(List<String> lines, Node n) {
        int b = n.getBegin().map(p -> p.line).orElse(0);
        int e = n.getEnd().map(p -> p.line).orElse(b);
        if (b <= 0 || b > lines.size()) return n.toString();
        return String.join("\n", lines.subList(b - 1, Math.min(lines.size(), e)));
    }

    private static String firstSentence(String s) {
        String t = s.replaceAll("\\s+", " ").trim();
        int dot = t.indexOf(". ");
        return dot > 0 ? t.substring(0, dot + 1) : (t.length() > 200 ? t.substring(0, 200) : t);
    }

    private void buildLookups() {
        for (MethodNode m : methods.values()) {
            byClassAndName.computeIfAbsent(m.classFqcn + "#" + m.name, k -> new ArrayList<>()).add(m.id);
            byName.computeIfAbsent(m.name, k -> new ArrayList<>()).add(m.id);
        }
        for (ClassNode c : classes.values()) {
            classesBySimple.computeIfAbsent(c.simpleName, k -> new ArrayList<>()).add(c);
        }
    }

    private void addCalls(String fromId, CallableDeclaration<?> cd, boolean resolve) {
        MethodNode from = methods.get(fromId);
        for (MethodCallExpr call : cd.findAll(MethodCallExpr.class)) {
            String target = null;
            if (resolve) {
                try {
                    ResolvedMethodDeclaration r = call.resolve();
                    List<String> params = new ArrayList<>();
                    for (int i = 0; i < r.getNumberOfParams(); i++) params.add(simpleTypeName(r.getParam(i).describeType()));
                    target = match(r.declaringType().getQualifiedName(), r.getName(), params);
                } catch (Exception | StackOverflowError ignored) {
                    // fall back to names
                }
            }
            if (target != null) {
                edge(fromId, target);
            } else {
                for (String t : fallbackTargets(from, call)) edge(fromId, t);
            }
        }
        for (ObjectCreationExpr oc : cd.findAll(ObjectCreationExpr.class)) {
            String target = null;
            if (resolve) {
                try {
                    ResolvedConstructorDeclaration r = oc.resolve();
                    List<String> params = new ArrayList<>();
                    for (int i = 0; i < r.getNumberOfParams(); i++) params.add(simpleTypeName(r.getParam(i).describeType()));
                    target = match(r.declaringType().getQualifiedName(), "<init>", params);
                } catch (Exception | StackOverflowError ignored) {
                    // fall back to names
                }
            }
            if (target == null) {
                List<ClassNode> cs = classesBySimple.getOrDefault(oc.getType().getNameAsString(), List.of());
                if (cs.size() == 1) target = pickByArity(byClassAndName.get(cs.get(0).fqcn + "#<init>"), oc.getArguments().size());
            }
            if (target != null) edge(fromId, target);
        }
        for (ExplicitConstructorInvocationStmt ec : cd.findAll(ExplicitConstructorInvocationStmt.class)) {
            try {
                ResolvedConstructorDeclaration r = ec.resolve();
                List<String> params = new ArrayList<>();
                for (int i = 0; i < r.getNumberOfParams(); i++) params.add(simpleTypeName(r.getParam(i).describeType()));
                String t = match(r.declaringType().getQualifiedName(), "<init>", params);
                if (t != null) edge(fromId, t);
            } catch (Exception | StackOverflowError ignored) {
                // skip
            }
        }
    }

    private List<String> fallbackTargets(MethodNode from, MethodCallExpr call) {
        String name = call.getNameAsString();
        int arity = call.getArguments().size();
        Optional<com.github.javaparser.ast.expr.Expression> scope = call.getScope();
        if (scope.isEmpty()) {
            String t = pickByArity(byClassAndName.get(from.classFqcn + "#" + name), arity);
            if (t != null) return List.of(t);
            ClassNode c = classes.get(from.classFqcn);
            if (c != null) {
                for (ClassNode a : ancestors(c)) {
                    t = pickByArity(byClassAndName.get(a.fqcn + "#" + name), arity);
                    if (t != null) return List.of(t);
                }
            }
            return List.of();
        }
        if (scope.get() instanceof NameExpr ne && Character.isUpperCase(ne.getNameAsString().charAt(0))) {
            for (ClassNode c : classesBySimple.getOrDefault(ne.getNameAsString(), List.of())) {
                String t = pickByArity(byClassAndName.get(c.fqcn + "#" + name), arity);
                if (t != null) return List.of(t);
            }
        }
        List<String> cands = byName.getOrDefault(name, List.of()).stream()
                .filter(id -> methods.get(id).paramTypes.size() == arity).toList();
        return cands.size() <= 3 ? cands : List.of();
    }

    private String match(String classFqcn, String name, List<String> params) {
        List<String> cands = byClassAndName.get(classFqcn + "#" + name);
        if (cands == null) return null;
        for (String id : cands) if (methods.get(id).paramTypes.equals(params)) return id;
        return pickByArity(cands, params.size());
    }

    private String pickByArity(List<String> cands, int arity) {
        if (cands == null) return null;
        for (String id : cands) {
            MethodNode m = methods.get(id);
            if (m.paramTypes.size() == arity
                    || (!m.paramTypes.isEmpty() && m.paramTypes.get(m.paramTypes.size() - 1).endsWith("..."))) {
                return id;
            }
        }
        return null;
    }

    private static String simpleTypeName(String described) {
        String t = described;
        int lt = t.indexOf('<');
        if (lt >= 0) t = t.substring(0, lt);
        boolean array = described.endsWith("[]");
        int dot = t.lastIndexOf('.');
        if (dot >= 0) t = t.substring(dot + 1);
        if (array && !t.endsWith("[]")) t = t + "[]";
        return t;
    }

    /** Interface/superclass method -> overriding method, so walking callers reaches callers of the interface. */
    private void addImplementationEdges() {
        for (ClassNode c : classes.values()) {
            for (ClassNode a : ancestors(c)) {
                for (String am : a.methodIds) {
                    MethodNode amn = methods.get(am);
                    if (amn.isConstructor) continue;
                    String impl = match(c.fqcn, amn.name, amn.paramTypes);
                    if (impl != null && !impl.equals(am)) edge(am, impl);
                }
            }
        }
    }

    public List<ClassNode> ancestors(ClassNode c) {
        List<ClassNode> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Deque<ClassNode> q = new ArrayDeque<>(List.of(c));
        while (!q.isEmpty()) {
            ClassNode cur = q.poll();
            for (String s : cur.superTypes) {
                for (ClassNode sc : classesBySimple.getOrDefault(s, List.of())) {
                    if (seen.add(sc.fqcn)) {
                        out.add(sc);
                        q.add(sc);
                    }
                }
            }
        }
        return out;
    }

    private void edge(String from, String to) {
        if (from.equals(to)) return;
        if (callees.computeIfAbsent(from, k -> new LinkedHashSet<>()).add(to)) {
            callers.computeIfAbsent(to, k -> new LinkedHashSet<>()).add(from);
            edgeCount++;
        }
    }

    // ---- queries ----

    public Set<String> callersOf(String id) { return callers.getOrDefault(id, Set.of()); }

    public Set<String> calleesOf(String id) { return callees.getOrDefault(id, Set.of()); }

    public int degree(String id) { return callersOf(id).size() + calleesOf(id).size(); }

    public boolean isHub(String id) {
        MethodNode m = methods.get(id);
        return m == null || HUB_NAMES.contains(m.name) || degree(id) > 40;
    }

    /** Can a test in the same package call this directly? */
    public boolean callableFromTest(MethodNode m) {
        if (m.inTestFile || m.visibility == MethodNode.Visibility.PRIVATE) return false;
        ClassNode c = classes.get(m.classFqcn);
        if (c == null || c.isPrivateNested) return false;
        return !(m.isConstructor && c.isAbstract);
    }

    public List<ClassNode> classesBySimpleName(String simple) { return classesBySimple.getOrDefault(simple, List.of()); }

    public List<String> methodsNamed(String name) { return byName.getOrDefault(name, List.of()); }

    public Collection<MethodNode> productionMethods() {
        return methods.values().stream().filter(m -> !m.inTestFile).toList();
    }

    public Collection<MethodNode> testMethods() {
        return methods.values().stream().filter(m -> m.isTest).toList();
    }

    public int edgeCount() { return edgeCount; }

    public long productionClassCount() { return classes.values().stream().filter(c -> !c.inTestFile).count(); }
}
