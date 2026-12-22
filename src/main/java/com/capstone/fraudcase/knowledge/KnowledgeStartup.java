package com.capstone.fraudcase.knowledge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Ingests the approved synthetic policy pack at startup. */
@Component
public class KnowledgeStartup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeStartup.class);

    private final PolicyKnowledgeService knowledgeService;
    private final LangChain4jPolicyKnowledgeService langChain4jKnowledgeService;

    public KnowledgeStartup(PolicyKnowledgeService knowledgeService,
                            LangChain4jPolicyKnowledgeService langChain4jKnowledgeService) {
        this.knowledgeService = knowledgeService;
        this.langChain4jKnowledgeService = langChain4jKnowledgeService;
    }

    @Override
    public void run(ApplicationArguments args) {
        var documents = knowledgeService.ingest();
        var langChain4jDocuments = langChain4jKnowledgeService.ingest();
        log.info("Policy knowledge ready: {} documents ingested ({} in LangChain4j embedding store)",
                documents.size(), langChain4jDocuments.size());
    }
}
