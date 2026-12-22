package com.capstone.fraudcase.langchain4j;

import com.capstone.fraudcase.application.RecommendationValidator;
import com.capstone.fraudcase.config.CapstoneProperties;
import com.capstone.fraudcase.domain.FraudCase;
import com.capstone.fraudcase.domain.FraudCaseContext;
import com.capstone.fraudcase.domain.FraudCaseRecommendation;
import com.capstone.fraudcase.domain.enums.CaseChannel;
import com.capstone.fraudcase.domain.enums.ClaimedIssue;
import com.capstone.fraudcase.knowledge.LangChain4jPolicyKnowledgeService;
import com.capstone.fraudcase.langchain4j.LangChain4jCaseMemoryStore;
import com.capstone.fraudcase.langchain4j.LangChain4jEvidenceTools;
import com.capstone.fraudcase.langchain4j.LangChain4jFraudCaseAgent;
import com.capstone.fraudcase.langchain4j.LangChain4jFraudCaseAssistant;
import com.capstone.fraudcase.tools.EvidenceTools;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Deterministic AI-Service test using an in-memory ChatModel stub. It verifies
 * the LangChain4j interface, resource prompts, typed structured-output mapping
 * and case-scoped memory without calling a live provider.
 */
class LangChain4jFraudCaseAgentTest {

    @Test
    void aiServiceMapsTypedOutputAndUsesCaseScopedMemory() {
        AtomicReference<ChatRequest> capturedRequest = new AtomicReference<>();
        ChatModel stubModel = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                capturedRequest.set(request);
                String json = """
                        {
                          "caseId":"model-claimed-id",
                          "classification":"INSUFFICIENT_EVIDENCE",
                          "riskLevel":"MEDIUM",
                          "recommendedRoute":"MANUAL_REVIEW",
                          "confidence":0.0,
                          "humanReviewRequired":true,
                          "evidenceSummary":[],
                          "policyCitations":[],
                          "missingInformation":["deterministic stub evidence gap"],
                          "rulesFired":[],
                          "toolTraceIds":[],
                          "rationale":"Deterministic stub response for schema validation; human review required."
                        }
                        """;
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from(json))
                        .modelName("deterministic-stub")
                        .build();
            }
        };

        EvidenceTools evidenceTools = mock(EvidenceTools.class);
        LangChain4jPolicyKnowledgeService policyService = mock(LangChain4jPolicyKnowledgeService.class);
        when(policyService.search(org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of());
        LangChain4jEvidenceTools toolAdapter = new LangChain4jEvidenceTools(evidenceTools, policyService);
        LangChain4jCaseMemoryStore memoryStore = new LangChain4jCaseMemoryStore();

        LangChain4jFraudCaseAssistant assistant = AiServices.builder(LangChain4jFraudCaseAssistant.class)
                .chatModel(stubModel)
                .tools(toolAdapter)
                .toolArgumentsErrorHandler(ToolArgumentsErrorHandler.sendExceptionMessageToLlm())
                .toolExecutionErrorHandler(ToolExecutionErrorHandler.failInvocationUnlessVisibleToLlm())
                .chatMemoryProvider(memoryId -> MessageWindowChatMemory.builder()
                        .id(memoryId)
                        .maxMessages(10)
                        .chatMemoryStore(memoryStore)
                        .build())
                .build();

        LangChain4jFraudCaseAgent agent = new LangChain4jFraudCaseAgent(
                toolAdapter, policyService, new RecommendationValidator(), new CapstoneProperties(), memoryStore);
        agent.useAssistantForTest(assistant);

        FraudCase fraudCase = new FraudCase("CASE-LC4J-TEST");
        fraudCase.setChannel(CaseChannel.CALL_CENTRE);
        fraudCase.setReportedAt(Instant.now());
        fraudCase.setCustomerRef("CUST-9F2A");
        fraudCase.setStatement("I do not recognise this purchase.");
        fraudCase.setRecognisesMerchant(false);
        fraudCase.setCardPossession(true);
        fraudCase.setClaimedIssue(ClaimedIssue.UNAUTHORISED);
        fraudCase.setConsentToInvestigate(true);

        FraudCaseRecommendation result = agent.analyze(new FraudCaseContext(fraudCase));

        assertEquals("INSUFFICIENT_EVIDENCE", result.getClassification());
        assertEquals("MANUAL_REVIEW", result.getRecommendedRoute());
        assertTrue(result.isHumanReviewRequired());
        assertEquals("CASE-LC4J-TEST", result.getCaseId(),
                "server-side case id must replace any model-claimed id");

        ChatRequest request = capturedRequest.get();
        assertNotNull(request, "stub model must receive a request");
        assertTrue(request.messages().stream().anyMatch(message ->
                message instanceof SystemMessage system
                        && system.text().contains("payment-fraud")),
                "resource-based system prompt must be sent");
        assertTrue(request.messages().stream().anyMatch(message ->
                message instanceof UserMessage user
                        && user.singleText().contains("CASE-LC4J-TEST")),
                "resource-based user prompt must receive the case summary");
        assertFalse(request.toolSpecifications().isEmpty(),
                "LangChain4j-annotated evidence tools must be registered");

        assertTrue(memoryStore.memoryContains("CASE-LC4J-TEST", "CASE-LC4J-TEST"),
                "interaction should be stored under the case memory id");
        assertFalse(memoryStore.memoryContains("CASE-OTHER", "CASE-LC4J-TEST"),
                "no other case memory may contain this case's interaction");
    }
}
