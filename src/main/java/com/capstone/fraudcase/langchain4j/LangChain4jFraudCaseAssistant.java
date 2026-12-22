package com.capstone.fraudcase.langchain4j;

import com.capstone.fraudcase.domain.FraudCaseRecommendation;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * Declarative LangChain4j AI Service. The typed return value is the exact
 * framework-neutral recommendation contract used by every processing mode.
 */
public interface LangChain4jFraudCaseAssistant {

    @SystemMessage(fromResource = "prompts/langchain4j-system.txt")
    @UserMessage(fromResource = "prompts/langchain4j-user.txt")
    FraudCaseRecommendation analyze(
            @MemoryId String caseId,
            @V("caseSummary") String caseSummary,
            @V("policyContext") String policyContext,
            @V("conversationContext") String conversationContext,
            @V("correctionNote") String correctionNote);

    @SystemMessage(fromResource = "prompts/langchain4j-chat-system.txt")
    String chat(@MemoryId String caseId, @UserMessage String message);
}
