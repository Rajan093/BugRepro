package io.bugrepro.core;

/** A git patch that adds the generated test file: apply with `git apply repro.patch`. */
public final class PatchBuilder {

    private PatchBuilder() {}

    public static String newFile(String path, String content) {
        String body = content.endsWith("\n") ? content : content + "\n";
        String[] lines = body.split("\n", -1);
        int n = lines.length - 1;
        StringBuilder sb = new StringBuilder();
        sb.append("diff --git a/").append(path).append(" b/").append(path).append('\n');
        sb.append("new file mode 100644\n");
        sb.append("--- /dev/null\n");
        sb.append("+++ b/").append(path).append('\n');
        sb.append("@@ -0,0 +1,").append(n).append(" @@\n");
        for (int i = 0; i < n; i++) sb.append('+').append(lines[i]).append('\n');
        return sb.toString();
    }
}
