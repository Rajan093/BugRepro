package io.bugrepro.index;

import java.util.ArrayList;
import java.util.List;

/** One class, interface, enum or record. */
public final class ClassNode {
    public String fqcn;
    public String simpleName;
    public String pkg;
    public String file;
    public boolean isPublic;
    public boolean isInterface;
    public boolean isAbstract;
    public boolean isNested;
    public boolean isPrivateNested;
    public boolean inTestFile;
    public boolean extendsTestCase;
    public boolean heavyTestSetup;   // @SpringBootTest and similar: avoid as an example
    public String javadoc;           // first sentence
    public List<String> imports = new ArrayList<>();
    public List<String> superTypes = new ArrayList<>();
    public List<String> methodIds = new ArrayList<>();
    public String fixture = "";      // fields and setUp/@Before methods of test classes
    public String source = "";       // full source of small test-helper classes (shown to the model)
}
