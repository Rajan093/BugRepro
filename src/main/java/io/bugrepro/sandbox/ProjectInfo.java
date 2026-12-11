package io.bugrepro.sandbox;

import java.util.List;

/**
 * A prepared project inside the sandbox.
 * @param cpFile   file in the container holding the test classpath
 * @param junit    "5", "4" or "3": which JUnit the generated test should use
 */
public record ProjectInfo(String buildTool, String repoDir, int javaVersion, String cpFile,
                          List<String> srcDirs, List<String> testDirs, String junit, String revision) {

    public String javaHome() { return "/opt/jdk/" + javaVersion; }
}
