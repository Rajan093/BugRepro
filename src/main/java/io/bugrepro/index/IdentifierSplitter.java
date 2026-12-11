package io.bugrepro.index;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns code names into words so natural-language reports and code share vocabulary:
 * getHeaderMap -> get header map, CSVParser -> csv parser, MAX_LINE -> max line.
 */
public final class IdentifierSplitter {

    private static final Pattern IDENT = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Pattern SPLIT = Pattern.compile(
            "(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|[_$]+|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])");

    /** A small synonym list for words users and code use differently. */
    private static final Map<String, List<String>> SYNONYMS = Map.ofEntries(
            Map.entry("col", List.of("column")), Map.entry("column", List.of("col")),
            Map.entry("idx", List.of("index")), Map.entry("index", List.of("idx")),
            Map.entry("str", List.of("string")), Map.entry("msg", List.of("message")),
            Map.entry("num", List.of("number")), Map.entry("number", List.of("num")),
            Map.entry("blank", List.of("empty")), Map.entry("empty", List.of("blank")),
            Map.entry("row", List.of("record", "line")), Map.entry("record", List.of("row")),
            Map.entry("line", List.of("row", "record")), Map.entry("lookup", List.of("get", "find")),
            Map.entry("look", List.of("get", "find")), Map.entry("find", List.of("get", "search")),
            Map.entry("remove", List.of("delete")), Map.entry("delete", List.of("remove")),
            Map.entry("add", List.of("insert", "append")), Map.entry("append", List.of("add")),
            Map.entry("crash", List.of("exception", "error")), Map.entry("crashes", List.of("exception", "error")),
            Map.entry("fails", List.of("exception", "error")), Map.entry("ignored", List.of("skip")),
            Map.entry("ignore", List.of("skip")), Map.entry("skip", List.of("ignore")),
            Map.entry("missing", List.of("null", "absent")), Map.entry("nothing", List.of("null", "empty")),
            Map.entry("null", List.of("missing")), Map.entry("wrong", List.of("invalid", "incorrect")),
            Map.entry("parse", List.of("parser", "read")), Map.entry("print", List.of("printer", "write", "format")),
            Map.entry("quotes", List.of("quote")), Map.entry("quoted", List.of("quote")),
            Map.entry("args", List.of("argument")), Map.entry("arg", List.of("argument")),
            Map.entry("option", List.of("opt")), Map.entry("opt", List.of("option")),
            Map.entry("config", List.of("configuration", "settings")), Map.entry("user", List.of("member")),
            Map.entry("member", List.of("user")), Map.entry("due", List.of("overdue", "deadline")),
            Map.entry("late", List.of("overdue")), Map.entry("overdue", List.of("late", "due")));

    private IdentifierSplitter() {}

    public static List<String> split(String ident) {
        List<String> out = new ArrayList<>();
        for (String p : SPLIT.split(ident)) {
            if (!p.isBlank()) out.add(p.toLowerCase());
        }
        return out;
    }

    /** Keeps each identifier and appends its parts: "getHeaderMap" -> "getheadermap get header map". */
    public static String expand(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        Matcher m = IDENT.matcher(text);
        while (m.find()) {
            String tok = m.group();
            List<String> parts = split(tok);
            sb.append(tok.toLowerCase()).append(' ');
            if (parts.size() > 1) parts.forEach(p -> sb.append(p).append(' '));
        }
        return sb.toString();
    }

    /** Words for a search query, with synonyms added. */
    public static String expandQuery(String text) {
        String base = expand(text);
        Set<String> words = new LinkedHashSet<>(List.of(base.split("\\s+")));
        List<String> extra = new ArrayList<>();
        for (String w : words) {
            List<String> syn = SYNONYMS.get(w);
            if (syn != null) extra.addAll(syn);
        }
        return base + " " + String.join(" ", extra);
    }
}
