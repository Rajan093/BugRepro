package io.bugrepro.index;

import io.bugrepro.TestFixtures;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CodeIndexTest {

    static CodeIndex index;

    @BeforeAll
    static void build() {
        index = TestFixtures.exampleIndex();
    }

    @Test
    void findsClassesMethodsAndTests() {
        assertThat(index.classes).containsKey("io.example.library.LibraryService");
        assertThat(index.methods).containsKey("io.example.library.FineCalculator#daysLate(Loan,LocalDate)");
        assertThat(index.testMethods()).extracting(m -> m.name).contains("borrowSetsDueDateTwoWeeksLater");
    }

    @Test
    void callEdgesGoBothWays() {
        String daysLate = "io.example.library.FineCalculator#daysLate(Loan,LocalDate)";
        String fineFor = "io.example.library.FineCalculator#fineFor(Loan,LocalDate)";
        assertThat(index.callersOf(daysLate)).contains(fineFor);
        assertThat(index.calleesOf(fineFor)).contains(daysLate);
        assertThat(index.callersOf(fineFor)).contains("io.example.library.LibraryService#currentFine(String,LocalDate)");
    }

    @Test
    void privateMethodsAreNotCallableFromTests() {
        MethodNode daysLate = index.methods.get("io.example.library.FineCalculator#daysLate(Loan,LocalDate)");
        MethodNode fineFor = index.methods.get("io.example.library.FineCalculator#fineFor(Loan,LocalDate)");
        assertThat(index.callableFromTest(daysLate)).isFalse();
        assertThat(index.callableFromTest(fineFor)).isTrue();
    }

    @Test
    void interfaceCallsReachImplementations() {
        String iface = "io.example.library.Notifier#notifyMember(Member,String)";
        String impl = "io.example.library.RecordingNotifier#notifyMember(Member,String)";
        assertThat(index.calleesOf(iface)).contains(impl);
    }

    @Test
    void testFixturesAndHelperSourcesAreKept() {
        assertThat(index.classes.get("io.example.library.LibraryServiceTest").fixture).contains("setUp");
        assertThat(index.classes.get("io.example.library.RecordingNotifier").source).contains("sent");
    }
}
