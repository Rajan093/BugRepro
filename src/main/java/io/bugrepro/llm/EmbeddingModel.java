package io.bugrepro.llm;

import java.util.List;

public interface EmbeddingModel {
    List<float[]> embed(List<String> texts);

    String id();

    /** Prefix for documents (some models, like nomic-embed, expect task prefixes). */
    default String documentPrefix() { return id().contains("nomic") ? "search_document: " : ""; }

    default String queryPrefix() { return id().contains("nomic") ? "search_query: " : ""; }
}
