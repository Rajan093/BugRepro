package io.bugrepro.retrieval;

import io.bugrepro.TestFixtures;
import io.bugrepro.index.Bm25Index;
import io.bugrepro.index.CodeIndex;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Retrieval without embeddings or an LLM: stack trace + names + BM25 + graph walk. */
class RetrieverTest {

    static CodeIndex index;
    static Retriever retriever;

    @BeforeAll
    static void build() {
        index = TestFixtures.exampleIndex();
        retriever = new Retriever(index, new Bm25Index(index), null, null);
    }

    private RetrievalResult retrieve(String issue) {
        String text = TestFixtures.issue(issue);
        return retriever.retrieve(ClueExtractor.extract(text.lines().findFirst().orElse(""), text), Retriever.Mode.HYBRID_GRAPH);
    }

    @Test
    void stackTraceLeadsToPublicEntryPoint() {
        RetrievalResult r = retrieve("03-fine-crash-for-unreturned-loan");
        assertThat(r.reportType()).isEqualTo(ReportType.STACK_TRACE);
        assertThat(r.seeds()).first().isEqualTo("io.example.library.FineCalculator#daysLate(Loan,LocalDate)");
        // daysLate is private: the walk goes up to a method a test can call.
        assertThat(r.entryPaths()).extracting(RetrievalResult.EntryPath::entryId)
                .contains("io.example.library.FineCalculator#fineFor(Loan,LocalDate)");
    }

    @Test
    void naturalLanguageReportFindsTheRightClass() {
        RetrievalResult r = retrieve("01-overdue-shows-books-not-late");
        assertThat(r.reportType()).isEqualTo(ReportType.NATURAL_LANGUAGE);
        assertThat(r.rankedClasses().subList(0, 3)).contains("io.example.library.LibraryService");
    }

    @Test
    void contextPackShowsHowToBuildInterfaces() {
        String text = TestFixtures.issue("02-reservation-not-notified");
        Clues clues = ClueExtractor.extract(text.lines().findFirst().orElse(""), text);
        RetrievalResult r = retriever.retrieve(clues, Retriever.Mode.HYBRID_GRAPH);
        ContextPack pack = ContextPack.build(clues, r, index, null, 8000);
        assertThat(pack.render()).contains("new RecordingNotifier()").contains("### Example test");
        assertThat(pack.targetPackage).isEqualTo("io.example.library");
    }
}
