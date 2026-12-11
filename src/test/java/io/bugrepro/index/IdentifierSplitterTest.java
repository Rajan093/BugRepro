package io.bugrepro.index;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IdentifierSplitterTest {

    @Test
    void splitsCamelCaseAcronymsAndSnakeCase() {
        assertThat(IdentifierSplitter.split("getHeaderMap")).containsExactly("get", "header", "map");
        assertThat(IdentifierSplitter.split("CSVParser")).containsExactly("csv", "parser");
        assertThat(IdentifierSplitter.split("MAX_LINE_LENGTH")).containsExactly("max", "line", "length");
    }

    @Test
    void expandKeepsOriginalAndAddsParts() {
        assertThat(IdentifierSplitter.expand("buildHeaderMap()").split(" "))
                .contains("buildheadermap", "build", "header", "map");
    }

    @Test
    void queryExpansionAddsSynonyms() {
        assertThat(IdentifierSplitter.expandQuery("blank row").split("\\s+")).contains("empty", "record");
        assertThat(List.of(IdentifierSplitter.expandQuery("col").split("\\s+"))).contains("column");
    }
}
