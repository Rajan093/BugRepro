package io.bugrepro.core;

import io.bugrepro.retrieval.ContextPack;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestTemplateTest {

    private ContextPack pack(String junit) {
        ContextPack p = new ContextPack();
        p.targetPackage = "io.example.library";
        p.targetClass = "FineCalculator";
        p.junit = junit;
        p.imports.add("import java.time.LocalDate;");
        return p;
    }

    @Test
    void wrapsABareMethodWithPackageImportsAndTestAnnotation() {
        TestTemplate.Wrapped w = TestTemplate.wrap(pack("5"), "void crashesForUnreturnedLoan() { int x = 1; }");
        assertThat(w.className()).isEqualTo("FineCalculatorBugReproTest");
        assertThat(w.source()).startsWith("package io.example.library;")
                .contains("import org.junit.jupiter.api.Test;")
                .contains("import java.time.LocalDate;")
                .contains("@Test")
                .contains("throws Exception");
    }

    @Test
    void keepsLifecycleMethodsAsTheyAre() {
        String code = "@BeforeEach\nvoid setUp() { }\n\n@Test\nvoid repro() { }";
        String src = TestTemplate.wrap(pack("5"), code).source();
        assertThat(src.indexOf("@Test")).isEqualTo(src.lastIndexOf("@Test"));
    }

    @Test
    void takesMembersAndImportsFromAWholeClass() {
        String code = "import java.math.BigDecimal;\npublic class Whatever {\n @Test public void t() { BigDecimal b = null; }\n}";
        TestTemplate.Wrapped w = TestTemplate.wrap(pack("4"), code);
        assertThat(w.source()).contains("import java.math.BigDecimal;").contains("import org.junit.Test;")
                .doesNotContain("class Whatever");
    }

    @Test
    void makesJUnit3StyleSetUpRunUnderJUnit4() {
        String src = TestTemplate.wrap(pack("4"), "protected void setUp() { }\n\n@Test\npublic void t() { }").source();
        assertThat(src).contains("@Before").contains("public void setUp()").doesNotContain("protected");
    }

    @Test
    void stripsExpectedExceptionFromJUnit4Annotation() {
        String src = TestTemplate.wrap(pack("4"), "@Test(expected = NullPointerException.class)\npublic void t() { }").source();
        assertThat(src).doesNotContain("expected");
    }
}
