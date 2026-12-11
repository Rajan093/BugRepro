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

/**
 * The small, focused context the LLM sees: report, call path to the suspect code, suspect bodies,
 * callable signatures and one example test. Sized to the model's token budget.
 */
public final class ContextPack {

    public String report = "";
    public String path = "";
    public String suspects = "";
    public String api = "";
    public String example = "";
    public String construction = "";
    public String entryHint = "";           // the simplest method a test can call to reach the bug
    public final List<String> extra = new ArrayList<>();

    public String targetPackage = "";
    public String targetClass = "Bug";
    public String testRoot = "src/test/java";
    public String junit = "4";
    public boolean testCase;             // example test extends junit.framework.TestCase
    public final Set<String> imports = new LinkedHashSet<>();

    private final List<String> remaining = new ArrayList<>();  // suspects not yet shown, for widening
    private CodeIndex index;
    private int budgetTokens;

    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("### Bug report\n").append(report).append("\n\n");
        if (!path.isBlank()) {
            sb.append("### How a test can reach the suspect code (call path; the first method is the one to call)\n")
                    .append(path).append("\n\n");
        }
        if (!suspects.isBlank()) sb.append("### Suspect code\n").append(suspects).append("\n");
        for (String e : extra) sb.append(e).append("\n");
        if (!api.isBlank()) sb.append("### Methods you may call\n").append(api).append("\n");
        if (!construction.isBlank()) sb.append("### How to create the objects these methods need\n").append(construction).append("\n");
        if (!example.isBlank()) {
            sb.append("### Example test from this project (copy its setup and style)\n").append(example).append("\n");
        }
        return sb.toString();
    }

    public int tokens() { return Text.tokens(render()); }

    /** Adds the next most likely suspect methods, used after a test that didn't trigger the bug. */
    public boolean widen(int n) {
        if (index == null || remaining.isEmpty()) return false;
        StringBuilder sb = new StringBuilder("### More related code\n");
        int added = 0;
        while (!remaining.isEmpty() && added < n && tokens() < budgetTokens * 1.3) {
            MethodNode m = index.methods.get(remaining.remove(0));
            if (m == null) continue;
            sb.append(ContextBuilder.methodBlock(m, 50));
            added++;
        }
        if (added > 0) extra.add(sb.toString());
        return added > 0;
    }

    void init(CodeIndex index, List<String> remaining, int budgetTokens) {
        this.index = index;
        this.remaining.addAll(remaining);
        this.budgetTokens = budgetTokens;
    }

    /** Builds the pack. */
    public static ContextPack build(Clues clues, RetrievalResult r, CodeIndex index, ProjectInfo project, int budgetTokens) {
        return ContextBuilder.build(clues, r, index, project, budgetTokens);
    }

    static String simpleOrQualified(ClassNode c) { return c.simpleName; }
}
