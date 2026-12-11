package io.bugrepro.core;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import io.bugrepro.retrieval.ContextPack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Wraps the model's test method in a class we control: the right package (so package-private code is reachable),
 * the example test's imports, and the right JUnit imports. This removes most compile errors from small models.
 */
public final class TestTemplate {

    public record Wrapped(String pkg, String className, String source) {
        public String fqcn() { return pkg.isEmpty() ? className : pkg + "." + className; }
    }

    private static final JavaParser PARSER = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));

    private TestTemplate() {}

    public static String className(ContextPack pack) {
        return pack.targetClass.replaceAll("[^A-Za-z0-9_]", "") + "BugReproTest";
    }

    public static Wrapped wrap(ContextPack pack, String generated) {
        String cls = className(pack);
        boolean junit3 = pack.junit.equals("3");
        boolean junit5 = pack.junit.equals("5");
        Set<String> generatedImports = new LinkedHashSet<>();
        List<String> members = new ArrayList<>();

        String code = generated.replaceAll("(?m)^\\s*package\\s+[\\w.]+\\s*;\\s*$", "");
        boolean parsed = false;
        if (code.matches("(?s).*\\bclass\\s+\\w+.*")) {
            ParseResult<CompilationUnit> pr = PARSER.parse(code);
            if (pr.isSuccessful() && pr.getResult().isPresent() && !pr.getResult().get().getTypes().isEmpty()) {
                CompilationUnit cu = pr.getResult().get();
                for (ImportDeclaration i : cu.getImports()) generatedImports.add(i.toString().trim());
                TypeDeclaration<?> td = cu.getType(0);
                for (BodyDeclaration<?> m : td.getMembers()) {
                    if (m.isConstructorDeclaration()) continue;
                    members.add(fixMember(m, junit3, junit5));
                }
                parsed = true;
            }
        }
        if (!parsed) {
            List<String> importLines = new ArrayList<>();
            StringBuilder body = new StringBuilder();
            for (String line : code.split("\n")) {
                if (line.trim().startsWith("import ")) importLines.add(line.trim());
                else body.append(line).append('\n');
            }
            generatedImports.addAll(importLines);
            ParseResult<CompilationUnit> pr = PARSER.parse("class __Wrapper {\n" + body + "\n}");
            if (pr.isSuccessful() && pr.getResult().isPresent()) {
                for (BodyDeclaration<?> m : pr.getResult().get().getType(0).getMembers()) members.add(fixMember(m, junit3, junit5));
            } else {
                members.add(body.toString());
            }
        }

        StringBuilder sb = new StringBuilder();
        if (!pack.targetPackage.isEmpty()) sb.append("package ").append(pack.targetPackage).append(";\n\n");
        for (String imp : imports(pack, generatedImports)) sb.append(imp).append('\n');
        sb.append("\npublic class ").append(cls).append(junit3 ? " extends TestCase" : "").append(" {\n\n");
        for (String m : members) {
            for (String line : m.split("\n")) sb.append("    ").append(line).append('\n');
            sb.append('\n');
        }
        sb.append("}\n");
        return new Wrapped(pack.targetPackage, cls, sb.toString());
    }

    private static String fixMember(BodyDeclaration<?> m, boolean junit3, boolean junit5) {
        if (m instanceof MethodDeclaration md) {
            boolean hasTest = md.getAnnotations().stream().anyMatch(a -> a.getNameAsString().endsWith("Test"));
            boolean otherAnnotation = md.getAnnotations().stream().anyMatch(a -> !a.getNameAsString().endsWith("Test")
                    && !a.getNameAsString().equals("Override"));
            String n = md.getNameAsString().toLowerCase();
            boolean lifecycle = n.equals("setup") || n.equals("teardown") || n.startsWith("before") || n.startsWith("after");
            boolean looksLikeTest = !otherAnnotation && !lifecycle && (md.getNameAsString().startsWith("test")
                    || md.getNameAsString().contains("Repro") || md.getNameAsString().contains("should")
                    || md.getType().isVoidType() && md.getParameters().isEmpty() && !md.isPrivate());
            md.getAnnotations().removeIf(a -> a.getNameAsString().equals("Override"));
            if (junit3) {
                md.getAnnotations().removeIf(a -> a.getNameAsString().endsWith("Test"));
                if (!md.getNameAsString().startsWith("test") && looksLikeTest) md.setName("test" + capitalize(md.getNameAsString()));
            } else if (!hasTest && looksLikeTest && !md.isStatic()) {
                md.addMarkerAnnotation("Test");
            }
            if (!md.isPrivate() && !md.isStatic() && (hasTest || looksLikeTest || lifecycle)) {
                md.removeModifier(com.github.javaparser.ast.Modifier.Keyword.PROTECTED);
                md.setPublic(true);
            }
            // JUnit 3 style setUp()/tearDown() without annotations would never run under JUnit 4/5.
            if (lifecycle && !junit3 && !otherAnnotation && !md.isStatic()) {
                boolean before = n.startsWith("setup") || n.startsWith("before");
                md.addMarkerAnnotation(junit5 ? (before ? "BeforeEach" : "AfterEach") : (before ? "Before" : "After"));
            }
            // Like a person would: let checked exceptions propagate instead of failing to compile.
            if ((hasTest || looksLikeTest || lifecycle) && md.getThrownExceptions().isEmpty()) {
                md.addThrownException(new com.github.javaparser.ast.type.ClassOrInterfaceType(null, "Exception"));
            }
            // Never let a generated test swallow the failure: drop expected= on @Test.
            md.getAnnotations().forEach(a -> {
                if (a.getNameAsString().equals("Test") && a.isNormalAnnotationExpr()) {
                    a.asNormalAnnotationExpr().getPairs().removeIf(p -> p.getNameAsString().equals("expected"));
                }
            });
        }
        return m.toString();
    }

    private static List<String> imports(ContextPack pack, Set<String> generated) {
        List<String> base = new ArrayList<>();
        switch (pack.junit) {
            case "5" -> {
                base.add("import org.junit.jupiter.api.Test;");
                base.add("import org.junit.jupiter.api.*;");
                base.add("import static org.junit.jupiter.api.Assertions.*;");
            }
            case "3" -> {
                base.add("import junit.framework.TestCase;");
            }
            default -> {
                base.add("import org.junit.Test;");
                base.add("import org.junit.*;");
                base.add("import static org.junit.Assert.*;");
            }
        }
        base.add("import java.util.*;");
        base.add("import java.io.*;");
        // Common JDK packages: the model is told not to write imports, so without these a test using e.g. LocalDate
        // (Gson #3196) can never compile. On-demand imports lose to the project's own classes, so they can't shadow them.
        base.add("import java.time.*;");
        base.add("import java.math.*;");
        base.add("import java.nio.charset.*;");
        base.add("import java.util.function.*;");
        base.add("import java.util.stream.*;");
        List<String> all = new ArrayList<>(base);
        all.addAll(pack.imports);
        all.addAll(generated);

        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> simpleNames = new HashSet<>();
        for (String imp : all) {
            String i = imp.trim();
            if (!i.startsWith("import ") || !i.endsWith(";") || !seen.add(i)) continue;
            if (!pack.junit.equals("5") && i.contains("org.junit.jupiter")) continue;
            if (pack.junit.equals("5") && (i.equals("import org.junit.Test;") || i.contains("org.junit.Assert")
                    || i.contains("org.junit.Before;") || i.contains("org.junit.After;"))) continue;
            if (!i.startsWith("import static") && !i.endsWith(".*;")) {
                String simple = i.substring(i.lastIndexOf('.') + 1, i.length() - 1);
                if (!simpleNames.add(simple)) continue;
            }
            out.add(i);
        }
        return out;
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
