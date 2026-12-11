package io.bugrepro.github;

/** A bug report: from a GitHub issue, a JIRA ticket, or pasted text. */
public record Issue(String title, String body, String url) {

    public static Issue fromText(String text) {
        String t = text == null ? "" : text.strip();
        int nl = t.indexOf('\n');
        String title = nl > 0 ? t.substring(0, nl) : t;
        title = title.replaceFirst("^#+\\s*", "");
        return new Issue(title.length() > 200 ? title.substring(0, 200) : title, nl > 0 ? t.substring(nl + 1).strip() : "", null);
    }
}
