package com.framework.rag;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * RAG over existing framework artifacts.
 *
 * The embedding model is supplied by LlmProviderFactory so RAG always uses the same
 * provider as the selected chat LLM. Each embedding model gets its own index file,
 * because vectors from different models have different dimensions and cannot be mixed.
 * When the embedding model is null (e.g. Claude Code), RAG is disabled and the
 * retriever returns no context.
 */
public class FrameworkRagService {

    private final EmbeddingModel embeddingModel;
    private volatile boolean enabled;
    private volatile String status;
    private final InMemoryEmbeddingStore<TextSegment> embeddingStore;
    private final Path indexStoragePath;

    public FrameworkRagService(String projectPath, EmbeddingModel embeddingModel, String indexId) {
        this(projectPath, embeddingModel, indexId, "selected provider has no embedding API");
    }

    /** @param disabledReason shown in the UI when embeddingModel is null */
    public FrameworkRagService(String projectPath, EmbeddingModel embeddingModel, String indexId, String disabledReason) {
        this.embeddingModel = embeddingModel;
        this.enabled = embeddingModel != null;
        this.status = enabled ? "RAG enabled (" + indexId + ")" : "RAG disabled: " + disabledReason;
        String safeId = (indexId == null || indexId.isBlank() ? "default" : indexId).replaceAll("[^A-Za-z0-9._-]", "_");
        this.indexStoragePath = Paths.get(projectPath, "target", "rag-index", "framework-embeddings-" + safeId + ".json");

        InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();
        if (embeddingModel != null && Files.exists(indexStoragePath)) {
            try {
                store = InMemoryEmbeddingStore.fromFile(indexStoragePath);
            } catch (Exception e) {
                System.err.println("[RAG] Ignoring unreadable index " + indexStoragePath + ": " + e.getMessage());
            }
        }
        this.embeddingStore = store;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** Human-readable RAG state, e.g. why it was switched off. */
    public String getStatus() {
        return status;
    }

    /** RAG is optional: any embedding failure switches it off for this run instead of failing the agents. */
    private void disable(String reason) {
        enabled = false;
        status = "RAG disabled: " + reason;
        System.err.println("[RAG] " + status + " -> agents will run without retrieved context.");
    }

    /**
     * Scans pages/, utils/, repository.xml and manual-tests/ inside projectPath and indexes them.
     */
    public void indexProjectArtifacts(String projectPath) {
        if (!isEnabled()) {
            System.out.println("[RAG] " + status);
            return;
        }

        // Fail fast with a clear message if the embedding model is missing or cannot embed
        try {
            embeddingModel.embed("connectivity check");
        } catch (Exception e) {
            disable(embeddingErrorHint(e));
            return;
        }

        List<Path> targetLocations = List.of(
                Paths.get(projectPath, "src", "main", "java", "pages"),
                Paths.get(projectPath, "src", "main", "java", "utils"),
                Paths.get(projectPath, "src", "test", "resources", "repository.xml"),
                Paths.get(projectPath, "manual-tests")
        );

        List<Document> documents = new ArrayList<>();

        for (Path location : targetLocations) {
            if (!Files.exists(location)) {
                continue;
            }

            if (Files.isRegularFile(location)) {
                addFileAsDocument(location, projectPath, documents);
            } else if (Files.isDirectory(location)) {
                try (Stream<Path> paths = Files.walk(location)) {
                    paths.filter(Files::isRegularFile)
                         .filter(p -> p.toString().endsWith(".java") || p.toString().endsWith(".xml"))
                         .forEach(p -> addFileAsDocument(p, projectPath, documents));
                } catch (IOException e) {
                    System.err.println("Warning: Failed walking directory " + location + ": " + e.getMessage());
                }
            }
        }

        if (documents.isEmpty()) {
            System.out.println("[RAG] No existing pages/, utils/, or repository.xml found yet. Starting with empty index.");
            return;
        }

        // Rebuild clean index so deleted/updated files don't leave stale chunks
        InMemoryEmbeddingStore<TextSegment> freshStore = new InMemoryEmbeddingStore<>();
        DocumentSplitter splitter = DocumentSplitters.recursive(800, 100);

        EmbeddingStoreIngestor ingestor = EmbeddingStoreIngestor.builder()
                .documentSplitter(splitter)
                .embeddingModel(embeddingModel)
                .embeddingStore(freshStore)
                .build();

        try {
            ingestor.ingest(documents);
        } catch (Exception e) {
            disable(embeddingErrorHint(e));
            return;
        }

        try {
            Files.createDirectories(indexStoragePath.getParent());
            freshStore.serializeToFile(indexStoragePath);
            System.out.println("[RAG] Indexed " + documents.size() + " framework artifact(s) into " + indexStoragePath.getFileName());
        } catch (IOException e) {
            System.err.println("[RAG] Failed to persist vector index: " + e.getMessage());
        }
    }

    private void addFileAsDocument(Path file, String projectPath, List<Document> documents) {
        try {
            String content = Files.readString(file);
            if (content.isBlank()) {
                return;
            }
            String relativePath = Paths.get(projectPath).relativize(file).toString().replace("\\", "/");
            // Prefix content with file path so the LLM knows exact class/package/file locations
            String enrichedContent = "FILE: " + relativePath + "\n" + content;
            Metadata metadata = Metadata.from("file_path", relativePath);
            documents.add(Document.from(enrichedContent, metadata));
        } catch (IOException e) {
            System.err.println("Warning: Could not read file " + file + ": " + e.getMessage());
        }
    }

    /**
     * ContentRetriever to attach to LangChain4j agents. Returns an empty retriever when RAG is disabled,
     * so agent builders never need a null check.
     */
    public ContentRetriever createContentRetriever() {
        if (!isEnabled()) {
            return query -> List.of();
        }

        InMemoryEmbeddingStore<TextSegment> activeStore = embeddingStore;
        if (Files.exists(indexStoragePath)) {
            try {
                activeStore = InMemoryEmbeddingStore.fromFile(indexStoragePath);
            } catch (Exception e) {
                System.err.println("[RAG] Could not reload index, using in-memory store: " + e.getMessage());
            }
        }

        ContentRetriever delegate = EmbeddingStoreContentRetriever.builder()
                .embeddingStore(activeStore)
                .embeddingModel(embeddingModel)
                .maxResults(5)      // Top 5 most relevant existing code/XML snippets
                .minScore(0.60)     // Filter out unrelated noise
                .build();

        // Never let a retrieval error break an agent call
        return query -> {
            if (!enabled) {
                return List.of();
            }
            try {
                return delegate.retrieve(query);
            } catch (Exception e) {
                disable(embeddingErrorHint(e));
                return List.of();
            }
        };
    }

    private static String embeddingErrorHint(Exception e) {
        String msg = String.valueOf(e.getMessage());
        String lower = msg.toLowerCase();
        if (lower.contains("not found") || lower.contains("--embeddings") || lower.contains("does not support embeddings")) {
            return "embedding model unavailable (" + msg + "). For Ollama run 'ollama pull nomic-embed-text' "
                    + "or set OLLAMA_EMBEDDING_MODEL to an embedding model you have.";
        }
        return msg;
    }
}
