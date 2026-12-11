package io.bugrepro.retrieval;

import java.util.List;
import java.util.Map;

/**
 * @param seeds         top fused methods (where the bug probably is)
 * @param rankedMethods all production methods in final order (seeds + graph propagation)
 * @param rankedClasses production classes in final order (used for the retrieval experiment)
 * @param entryPaths    call paths from a method a test can call down to a seed
 * @param exampleTests  existing test methods that show how to use the entry points
 * @param signals       top ids per signal, for the trace
 */
public record RetrievalResult(List<String> seeds, List<String> rankedMethods, List<String> rankedClasses,
                              List<EntryPath> entryPaths, List<String> exampleTests,
                              Map<String, List<String>> signals, ReportType reportType, boolean repoMapUsed) {

    /** @param chain entry first, seed last */
    public record EntryPath(String entryId, List<String> chain) {}
}
