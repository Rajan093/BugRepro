package io.bugrepro.llm;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pulls Java code out of a model reply: drops reasoning text, takes the largest code block. */
public final class CodeExtractor {

    private static final Pattern THINK = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern FENCE = Pattern.compile("(?s)```[a-zA-Z]*\\s*\\n(.*?)```");

    private CodeExtractor() {}

    public static String extract(String reply) {
        String text = THINK.matcher(reply == null ? "" : reply).replaceAll("");
        int open = text.indexOf("<think>");
        if (open >= 0) text = text.substring(0, open);
        Matcher m = FENCE.matcher(text);
        String best = null;
        while (m.find()) {
            String block = m.group(1);
            if (best == null || block.length() > best.length()) best = block;
        }
        if (best != null) return best.strip();
        int fence = text.indexOf("```");
        if (fence >= 0) {
            String rest = text.substring(fence + 3);
            int nl = rest.indexOf('\n');
            return (nl >= 0 ? rest.substring(nl + 1) : rest).replace("```", "").strip();
        }
        return text.strip();
    }
}
