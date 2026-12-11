package io.bugrepro.index;

import java.util.List;

/** One method or constructor in the code graph. */
public final class MethodNode {

    public enum Visibility { PUBLIC, PROTECTED, PACKAGE, PRIVATE }

    public String id;            // pkg.Class#name(Type1,Type2)
    public String classFqcn;
    public String className;     // simple name
    public String pkg;
    public String name;          // "<init>" for constructors
    public List<String> paramTypes;
    public String signature;     // declaration without body
    public Visibility visibility;
    public boolean isStatic;
    public boolean isConstructor;
    public boolean isAbstract;
    public boolean isTest;       // a test method (in a test source root)
    public boolean inTestFile;
    public String file;          // path relative to the repo
    public int startLine;
    public int endLine;
    public String javadoc;
    public String source;        // original source text of the declaration
    public List<String> strings; // string literals (error messages are valuable search terms)
    public String comments;

    public String displayName() {
        return className + "." + (isConstructor ? "<init>" : name) + "(" + String.join(", ", paramTypes) + ")";
    }

    public int lines() { return Math.max(1, endLine - startLine + 1); }
}
