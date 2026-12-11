package io.bugrepro.retrieval;

import java.util.List;
import java.util.Set;

/**
 * What a bug report says, pulled out with regexes (no LLM).
 * @param frames       stack frames "pkg.Class#method:line"
 * @param codeNames    identifiers that look like code (CamelCase words, method calls, Class.method)
 * @param quoted       quoted inputs and inline code
 * @param crashWords   the report talks about an exception/crash without naming the type
 * @param expectedException  simple name of the exception the report says SHOULD be thrown instead of what happens now
 *                           ("should throw X", or X in an "Expected behavior" section but not in "Actual"), else null
 */
public record Clues(String title, String body, List<String> frames, Set<String> exceptionTypes,
                    Set<String> codeNames, List<String> quoted, String expected, String actual,
                    boolean crashWords, String expectedException) {

    public String fullText() { return (title == null ? "" : title) + "\n" + (body == null ? "" : body); }
}
