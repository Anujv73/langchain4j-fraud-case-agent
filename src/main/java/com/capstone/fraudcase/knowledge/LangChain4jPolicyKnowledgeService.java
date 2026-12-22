package com.capstone.fraudcase.knowledge;

import com.capstone.fraudcase.config.CapstoneProperties;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.EmbeddingStoreIngestor;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * LangChain4j-native policy retrieval path for the optional implementation.
 * It reuses the exact policy files and section-chunking rules as the baseline,
 * but ingestion, embedding storage and retrieval use LangChain4j primitives:
 * {@link EmbeddingStoreIngestor}, {@link InMemoryEmbeddingStore} and
 * {@link EmbeddingStoreContentRetriever}.
 */
@Service
public class LangChain4jPolicyKnowledgeService {

    private static final Logger log = LoggerFactory.getLogger(LangChain4jPolicyKnowledgeService.class);

    private final CapstoneProperties properties;
    private final LangChain4jHashingEmbeddingModel embeddingModel = new LangChain4jHashingEmbeddingModel();
    private final List<PolicyKnowledgeService.IngestedDocument> ingested = new ArrayList<>();
    private volatile InMemoryEmbeddingStore<TextSegment> embeddingStore = new InMemoryEmbeddingStore<>();

    public LangChain4jPolicyKnowledgeService(CapstoneProperties properties) {
        this.properties = properties;
    }

    /** Re-ingest the approved policy pack into a fresh in-memory embedding store. */
    public synchronized List<PolicyKnowledgeService.IngestedDocument> ingest() {
        List<PolicyKnowledgeService.IngestedDocument> result = new ArrayList<>();
        try {
            PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            Resource[] resources = resolver.getResources(properties.getKnowledge().getDirectory() + "*.md");
            List<Document> chunks = new ArrayList<>();
            for (Resource resource : resources) {
                String text = resource.getContentAsString(StandardCharsets.UTF_8);
                String source = resource.getFilename();
                List<org.springframework.ai.document.Document> sourceChunks =
                        PolicyKnowledgeService.chunk(source, text);
                for (org.springframework.ai.document.Document chunk : sourceChunks) {
                    chunks.add(Document.from(chunk.getText(), Metadata.from(chunk.getMetadata())));
                }
                result.add(new PolicyKnowledgeService.IngestedDocument(source,
                        PolicyKnowledgeService.headerValue(text, "documentId"),
                        PolicyKnowledgeService.headerValue(text, "version"), sourceChunks.size()));
            }

            InMemoryEmbeddingStore<TextSegment> freshStore = new InMemoryEmbeddingStore<>();
            EmbeddingStoreIngestor ingestor = EmbeddingStoreIngestor.builder()
                    .embeddingModel(embeddingModel)
                    .embeddingStore(freshStore)
                    .build();
            ingestor.ingest(chunks);
            embeddingStore = freshStore;
            ingested.clear();
            ingested.addAll(result);
            log.info("LangChain4j embedding store ingested {} policy documents into {} chunks",
                    result.size(), chunks.size());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to ingest policy documents with LangChain4j", e);
        }
        return result;
    }

    public List<PolicyKnowledgeService.IngestedDocument> ingestedDocuments() {
        return List.copyOf(ingested);
    }

    /** Top-K similarity search with configured threshold, exposed in the shared hit contract. */
    public List<PolicyKnowledgeService.PolicyHit> search(String query) {
        if (embeddingStore.isEmpty()) {
            ingest();
        }
        // LangChain4j embedding stores use a relevance score in [0,1], while the
        // shared configuration and the Spring AI baseline express cosine similarity
        // in [-1,1]. Convert at the boundary so both retrieval paths apply exactly
        // the same effective threshold and return the same score contract.
        double relevanceThreshold = (properties.getRetrieval().getSimilarityThreshold() + 1.0) / 2.0;
        EmbeddingStoreContentRetriever retriever = EmbeddingStoreContentRetriever.builder()
                .embeddingStore(embeddingStore)
                .embeddingModel(embeddingModel)
                .maxResults(properties.getRetrieval().getTopK())
                .minScore(relevanceThreshold)
                .build();

        List<PolicyKnowledgeService.PolicyHit> hits = new ArrayList<>();
        for (Content content : retriever.retrieve(Query.from(query))) {
            TextSegment segment = content.textSegment();
            Map<String, Object> meta = segment.metadata().toMap();
            Object score = content.metadata().get(ContentMetadata.SCORE);
            double cosineScore = score instanceof Number number
                    ? (number.doubleValue() * 2.0) - 1.0 : 0.0;
            hits.add(new PolicyKnowledgeService.PolicyHit(
                    str(meta, "source"), str(meta, "section"), str(meta, "chunkId"),
                    cosineScore, segment.text(), str(meta, "documentId"), str(meta, "version")));
        }
        return hits;
    }

    public int embeddingCount() {
        return embeddingStore.size();
    }

    private static String str(Map<String, Object> meta, String key) {
        Object value = meta.get(key);
        return value != null ? value.toString() : null;
    }
}
