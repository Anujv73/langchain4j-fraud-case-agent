package com.capstone.fraudcase;

import com.capstone.fraudcase.config.CapstoneProperties;
import com.capstone.fraudcase.knowledge.LangChain4jPolicyKnowledgeService;
import com.capstone.fraudcase.knowledge.PolicyKnowledgeService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies the LangChain4j-native RAG path: EmbeddingStoreIngestor,
 * in-memory EmbeddingStore and EmbeddingStoreContentRetriever using the same
 * synthetic knowledge pack and retrieval contract as the baseline.
 */
class LangChain4jPolicyKnowledgeServiceTest {

    private LangChain4jPolicyKnowledgeService service() {
        LangChain4jPolicyKnowledgeService service =
                new LangChain4jPolicyKnowledgeService(new CapstoneProperties());
        service.ingest();
        return service;
    }

    @Test
    void embeddingStoreIngestsApprovedPolicyPack() {
        LangChain4jPolicyKnowledgeService service = service();
        assertEquals(6, service.ingestedDocuments().size(), "six synthetic policy documents");
        assertEquals(31, service.embeddingCount(), "all section chunks embedded exactly once");
    }

    @Test
    void relevantQueryRetrievesGroundedPolicyMetadata() {
        List<PolicyKnowledgeService.PolicyHit> hits =
                service().search("unrecognised card-not-present transaction");
        assertFalse(hits.isEmpty(), "expected retrieval for a relevant query");
        PolicyKnowledgeService.PolicyHit best = hits.get(0);
        assertNotNull(best.source());
        assertNotNull(best.section());
        assertNotNull(best.chunkId());
        assertNotNull(best.documentId());
        assertNotNull(best.version());
        assertTrue(best.score() > 0);
        assertTrue(best.source().contains("card-dispute") || best.source().contains("fraud-escalation"),
                "unexpected top source: " + best.source());
    }

    @Test
    void irrelevantQueryAbstains() {
        List<PolicyKnowledgeService.PolicyHit> hits = service().search("zzqxjk nonsenseterm");
        assertTrue(hits.isEmpty(), "no chunk should clear the threshold for gibberish — abstain");
    }

    @Test
    void reIngestionReplacesEmbeddingStoreWithoutDuplicates() {
        LangChain4jPolicyKnowledgeService service = service();
        int firstCount = service.search("unrecognised card-not-present transaction").size();
        int firstEmbeddingCount = service.embeddingCount();
        service.ingest();
        assertEquals(firstCount, service.search("unrecognised card-not-present transaction").size());
        assertEquals(firstEmbeddingCount, service.embeddingCount(),
                "re-ingestion must replace rather than accumulate embeddings");
    }
}
