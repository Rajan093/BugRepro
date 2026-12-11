package io.bugrepro.retrieval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Regex-based extraction of stack frames, exception types, code names, inputs and expected/actual values. */
public final class ClueExtractor {

    private static final Pattern FRAME = Pattern.compile("at\\s+([\\w$.]+)\\.([\\w$<>]+)\\(([\\w$]+\\.java):(\\d+)\\)");
    private static final Pattern EXCEPTION = Pattern.compile("\\b((?:[a-z][\\w]*\\.)*[A-Z]\\w*(?:Exception|Error))\\b");
    private static final Pattern CAMEL = Pattern.compile("\\b([A-Z][a-z0-9]+(?:[A-Z][a-zA-Z0-9]*)+|[A-Z]{2,}[a-z]\\w*)\\b");
    private static final Pattern CALL = Pattern.compile("\\b([a-z][a-zA-Z0-9_]*[A-Z][a-zA-Z0-9_]*|[a-z][a-zA-Z0-9_]{2,})\\s*\\(");
    private static final Pattern DOTTED = Pattern.compile("\\b([A-Z][\\w]*)[.#]([a-z][\\w]*)\\b");
    private static final Pattern QUOTED = Pattern.compile("\"([^\"\\n]{1,200})\"|`([^`\\n]{1,200})`|'([^'\\n]{2,120})'");
    private static final Pattern CODE_BLOCK = Pattern.compile("(?s)(?:```|\\{code[^}]*\\}|\\{noformat\\})(.*?)(?:```|\\{code\\}|\\{noformat\\})");
    private static final Pattern EXPECTED = Pattern.compile("(?im)(?:expected|should(?: be| return)?|correct (?:result|output) (?:is|would be))\\s*[:=]?\\s*(.{1,200})");
    private static final Pattern ACTUAL = Pattern.compile("(?im)(?:but (?:was|got|is|returns?)|actual(?:ly)?|instead (?:of|it)|returns|got)\\s*[:=]?\\s*(.{1,200})");
    private static final Pattern SHOULD_THROW = Pattern.compile(
            "\\b(?i:should\\s+(?:instead\\s+)?(?:throw|raise|fail\\s+with|result\\s+in|be\\s+wrapped\\s+in)\\s+(?:an?\\s+)?)"
            + "[`'\"]?((?:[a-z]\\w*\\.)*[A-Z]\\w*(?:Exception|Error))");
    /** "Expected behavior/result" ... up to "Actual behavior/result" (GitHub issue templates, JIRA). */
    private static final Pattern EXPECTED_SECTION = Pattern.compile(
            "(?is)expected\\s+(?:behaviou?r|result|outcome)\\W*(.{1,800}?)(?=actual\\s+(?:behaviou?r|result|outcome)|$)");
    private static final Pattern ACTUAL_SECTION = Pattern.compile(
            "(?is)actual\\s+(?:behaviou?r|result|outcome)\\W*(.{1,800})");
    private static final Pattern CRASH = Pattern.compile("(?i)\\b(crash(?:es|ed)?|exception|throws?|thrown|stack ?trace|NPE)\\b");
    private static final Set<String> STOP = Set.of("When", "The", "This", "That", "However", "Java", "JavaDoc", "JUnit",
            "GitHub", "README", "TODO", "FIXME", "JIRA", "IntelliJ", "JavaScript", "MacOS", "OpenJDK", "JSON", "XML");

    private ClueExtractor() {}

    public static Clues extract(String title, String body) {
        String text = (title == null ? "" : title) + "\n" + (body == null ? "" : body);
        List<String> frames = new ArrayList<>();
        Matcher f = FRAME.matcher(text);
        while (f.find()) frames.add(f.group(1) + "#" + f.group(2) + ":" + f.group(4));

        Set<String> exceptions = new LinkedHashSet<>();
        Matcher e = EXCEPTION.matcher(text);
        while (e.find()) {
            String full = e.group(1);
            String simple = full.substring(full.lastIndexOf('.') + 1);
            if (!simple.equals("Error") && !simple.equals("Exception")) exceptions.add(simple);
        }

        Set<String> names = new LinkedHashSet<>();
        Matcher c = CAMEL.matcher(text);
        while (c.find()) if (!STOP.contains(c.group(1))) names.add(c.group(1));
        Matcher call = CALL.matcher(text);
        while (call.find()) names.add(call.group(1));
        Matcher d = DOTTED.matcher(text);
        while (d.find()) {
            names.add(d.group(1));
            names.add(d.group(2));
            names.add(d.group(1) + "." + d.group(2));
        }
        names.removeIf(n -> exceptions.contains(n) || n.length() < 3);

        List<String> quoted = new ArrayList<>();
        Matcher cb = CODE_BLOCK.matcher(text);
        while (cb.find() && quoted.size() < 10) quoted.add(cb.group(1).strip());
        Matcher q = QUOTED.matcher(text);
        while (q.find() && quoted.size() < 20) {
            for (int i = 1; i <= 3; i++) if (q.group(i) != null) quoted.add(q.group(i));
        }

        String expected = firstGroup(EXPECTED, text);
        String actual = firstGroup(ACTUAL, text);
        boolean crash = CRASH.matcher(text).find();
        return new Clues(title, body, frames, exceptions, names, quoted, expected, actual, crash, expectedException(text));
    }

    /** The exception the report wants instead of the current behaviour, or null. */
    static String expectedException(String text) {
        Matcher s = SHOULD_THROW.matcher(text);
        if (s.find()) return simpleName(s.group(1));
        Matcher ex = EXPECTED_SECTION.matcher(text);
        if (!ex.find()) return null;
        Matcher ac = ACTUAL_SECTION.matcher(text);
        String actualPart = ac.find() ? ac.group(1) : "";
        Set<String> actualTypes = new LinkedHashSet<>();
        Matcher ae = EXCEPTION.matcher(actualPart);
        while (ae.find()) actualTypes.add(simpleName(ae.group(1)));
        Matcher ee = EXCEPTION.matcher(ex.group(1));
        while (ee.find()) {
            String t = simpleName(ee.group(1));
            if (!t.equals("Exception") && !t.equals("Error") && !actualTypes.contains(t) && !actualTypes.isEmpty()) return t;
        }
        return null;
    }

    private static String simpleName(String type) { return type.substring(type.lastIndexOf('.') + 1); }

    private static String firstGroup(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1).trim() : null;
    }
}
