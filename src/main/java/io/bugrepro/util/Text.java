package io.bugrepro.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

/** Small text helpers. */
public final class Text {

    private Text() {}

    /** Rough token estimate (about 4 characters per token for code and English). */
    public static int tokens(String s) {
        return s == null ? 0 : (s.length() + 3) / 4;
    }

    public static String truncate(String s, int maxChars) {
        if (s == null) return "";
        return s.length() <= maxChars ? s : s.substring(0, maxChars) + "\n...[truncated]";
    }

    public static String firstLines(String s, int n) {
        if (s == null) return "";
        List<String> lines = s.lines().limit(n).collect(Collectors.toList());
        String joined = String.join("\n", lines);
        return s.lines().count() > n ? joined + "\n..." : joined;
    }

    public static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String shortId() {
        return Long.toString(System.currentTimeMillis(), 36) + Integer.toString((int) (Math.random() * 1296), 36);
    }

    /** Quotes a value for use inside a single-quoted bash string. */
    public static String shq(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    /** Levenshtein distance, used to suggest the nearest real symbol name. */
    public static int distance(String a, String b) {
        a = a.toLowerCase();
        b = b.toLowerCase();
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
