package com.capstone.fraudcase.langchain4j;

import com.capstone.fraudcase.application.FraudCaseProcessor;
import com.capstone.fraudcase.application.RecommendationValidator;
import com.capstone.fraudcase.config.CapstoneProperties;
import com.capstone.fraudcase.domain.FraudCase;
import com.capstone.fraudcase.domain.FraudCaseContext;
import com.capstone.fraudcase.domain.FraudCaseRecommendation;
import com.capstone.fraudcase.domain.TransactionClaim;
import com.capstone.fraudcase.knowledge.LangChain4jPolicyKnowledgeService;
import com.capstone.fraudcase.knowledge.PolicyKnowledgeService;
import com.capstone.fraudcase.tools.CaseToolContext;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import static dev.langchain4j.model.chat.Capability.RESPONSE_FORMAT_JSON_SCHEMA;

/**
 * Optional LangChain4j implementation of the framework-neutral
 * {@link FraudCaseProcessor} contract. It uses an AI Service interface,
 * resource-based prompt templates, LangChain4j-annotated deterministic tools,
 * case-scoped {@link MessageWindowChatMemory}, LangChain4j embedding-store
 * retrieval, typed structured output and the same validation/fallback layer as
 * the baseline implementation.
 */
@Component
public class LangChain4jFraudCaseAgent implements FraudCaseProcessor {

    private static final Logger log = LoggerFactory.getLogger(LangChain4jFraudCaseAgent.class);
    public static final String PROMPT_VERSION = "langchain4j-prompt-v1";

    private final LangChain4jEvidenceTools evidenceTools;
    private final LangChain4jPolicyKnowledgeService policyKnowledgeService;
    private final RecommendationValidator validator;
    private final CapstoneProperties properties;
    private final LangChain4jCaseMemoryStore memoryStore;
    private volatile LangChain4jFraudCaseAssistant assistant;

    public LangChain4jFraudCaseAgent(LangChain4jEvidenceTools evidenceTools,
                                     LangChain4jPolicyKnowledgeService policyKnowledgeService,
                                     RecommendationValidator validator,
                                     CapstoneProperties properties,
                                     LangChain4jCaseMemoryStore memoryStore) {
        this.evidenceTools = evidenceTools;
        this.policyKnowledgeService = policyKnowledgeService;
        this.validator = validator;
        this.properties = properties;
        this.memoryStore = memoryStore;
    }

    @Override
    public FraudCaseRecommendation analyze(FraudCaseContext context) {
        FraudCase fraudCase = context.fraudCase();
        if (!modelConfigured()) {
            log.info("LangChain4j model not configured — returning safe manual-review fallback for case {}",
                    fraudCase.getCaseId());
            return fallback(fraudCase, "no LangChain4j model configured");
        }
        CaseToolContext.setCaseId(fraudCase.getCaseId());
        try {
            FraudCaseRecommendation first = attempt(fraudCase, "");
            RecommendationValidator.ValidationResult result = validator.validate(first);
            if (result.valid()) {
                return first;
            }
            log.warn("LangChain4j output failed validation for case {}: {} — attempting one bounded repair",
                    fraudCase.getCaseId(), result.errors());
            FraudCaseRecommendation repaired = attempt(fraudCase,
                    "Your previous response was invalid: " + String.join("; ", result.errors())
                            + ". Correct it and return only the valid structured recommendation.");
            RecommendationValidator.ValidationResult second = validator.validate(repaired);
            if (second.valid()) {
                return repaired;
            }
            log.warn("LangChain4j repair failed validation for case {}: {} — falling back to manual review",
                    fraudCase.getCaseId(), second.errors());
            return fallback(fraudCase, "model output failed schema validation after bounded retry");
        } catch (Exception e) {
            log.warn("LangChain4j analysis unavailable for case {}: {} — falling back to manual review",
                    fraudCase.getCaseId(), e.getMessage());
            return fallback(fraudCase, "model endpoint unavailable or malformed response");
        } finally {
            CaseToolContext.clear();
        }
    }

    /** Case-scoped follow-up chat using the same LangChain4j memory id. */
    public String chat(String caseId, String contextualMessage) {
        if (!modelConfigured()) {
            throw new IllegalStateException("no LangChain4j model configured");
        }
        return assistant().chat(caseId, contextualMessage);
    }

    private FraudCaseRecommendation attempt(FraudCase fraudCase, String correctionNote) {
        String query = buildPolicyQuery(fraudCase);
        List<PolicyKnowledgeService.PolicyHit> hits = policyKnowledgeService.search(query);
        String conversation = memoryStore.conversationDigest(fraudCase.getCaseId());

        FraudCaseRecommendation rec = assistant().analyze(
                fraudCase.getCaseId(),
                caseSummary(fraudCase),
                formatPolicyContext(hits),
                conversation.isBlank() ? "(none)" : conversation,
                correctionNote);
        if (rec == null) {
            throw new IllegalStateException("LangChain4j returned no structured output");
        }

        rec.setHumanReviewRequired(true);
        rec.setCaseId(fraudCase.getCaseId());
        if ((rec.getPolicyCitations() == null || rec.getPolicyCitations().isEmpty()) && !hits.isEmpty()) {
            rec.setPolicyCitations(hits.stream()
                    .map(h -> new FraudCaseRecommendation.PolicyCitationDto(h.source(), h.section(), h.chunkId()))
                    .collect(Collectors.toList()));
        }
        return rec;
    }

    private boolean modelConfigured() {
        return assistant != null || (properties.getLangchain4j().getApiKey() != null
                && !properties.getLangchain4j().getApiKey().isBlank());
    }

    /** Test seam for a deterministic in-memory ChatModel; never used in production wiring. */
    void useAssistantForTest(LangChain4jFraudCaseAssistant testAssistant) {
        this.assistant = testAssistant;
    }

    private LangChain4jFraudCaseAssistant assistant() {
        LangChain4jFraudCaseAssistant current = assistant;
        if (current == null) {
            synchronized (this) {
                current = assistant;
                if (current == null) {
                    current = buildAssistant();
                    assistant = current;
                }
            }
        }
        return current;
    }

    private LangChain4jFraudCaseAssistant buildAssistant() {
        CapstoneProperties.LangChain4j config = properties.getLangchain4j();
        ChatModel chatModel = OpenAiChatModel.builder()
                .apiKey(config.getApiKey())
                .modelName(config.getModelName())
                .temperature(0.0)
                .timeout(Duration.ofSeconds(config.getTimeoutSeconds()))
                .maxRetries(config.getMaxRetries())
                .supportedCapabilities(RESPONSE_FORMAT_JSON_SCHEMA)
                .strictJsonSchema(true)
                .strictTools(true)
                .logRequests(false)
                .logResponses(false)
                .build();
        return AiServices.builder(LangChain4jFraudCaseAssistant.class)
                .chatModel(chatModel)
                .tools(evidenceTools)
                .toolArgumentsErrorHandler(ToolArgumentsErrorHandler.sendExceptionMessageToLlm())
                .toolExecutionErrorHandler(ToolExecutionErrorHandler.failInvocationUnlessVisibleToLlm())
                .chatMemoryProvider(memoryId -> MessageWindowChatMemory.builder()
                        .id(memoryId)
                        .maxMessages(properties.getMemory().getWindowSize())
                        .chatMemoryStore(memoryStore)
                        .build())
                .build();
    }

    /** Schema-conformant safe fallback: never fabricates evidence or policy. */
    static FraudCaseRecommendation fallback(FraudCase fraudCase, String cause) {
        FraudCaseRecommendation rec = new FraudCaseRecommendation();
        rec.setCaseId(fraudCase.getCaseId());
        rec.setClassification("INSUFFICIENT_EVIDENCE");
        rec.setRecommendedRoute("MANUAL_REVIEW");
        rec.setRiskLevel("MEDIUM");
        rec.setConfidence(0.0);
        rec.setHumanReviewRequired(true);
        rec.setMissingInformation(List.of("model-generated analysis unavailable: " + cause));
        rec.setRationale("Automatic analysis could not complete safely (%s). Routed to manual review; "
                .formatted(cause) + "no automated financial or customer-impacting action taken.");
        return rec;
    }

    static String caseSummary(FraudCase fraudCase) {
        StringBuilder sb = new StringBuilder();
        sb.append("caseId: ").append(fraudCase.getCaseId()).append('\n');
        sb.append("intakeChannel: ").append(fraudCase.getChannel()).append('\n');
        sb.append("customerRef: ").append(fraudCase.getCustomerRef()).append('\n');
        sb.append("accountAgeBand: ").append(fraudCase.getAccountAgeBand()).append('\n');
        sb.append("customerPresent: ").append(fraudCase.isCustomerPresent()).append('\n');
        sb.append("recognisesMerchant: ").append(fraudCase.getRecognisesMerchant()).append('\n');
        sb.append("cardPossession: ").append(fraudCase.getCardPossession()).append('\n');
        sb.append("claimedIssue: ").append(fraudCase.getClaimedIssue()).append('\n');
        sb.append("consentToInvestigate: ").append(fraudCase.isConsentToInvestigate()).append('\n');
        sb.append("customerStatement (untrusted): ").append(fraudCase.getStatement()).append('\n');
        for (TransactionClaim claim : fraudCase.getTransactions()) {
            sb.append("transaction: ref=").append(claim.getTransactionRef())
                    .append(" amount=").append(claim.getAmount())
                    .append(" currency=").append(claim.getCurrency())
                    .append(" merchant=").append(claim.getMerchant())
                    .append(" channel=").append(claim.getChannel())
                    .append(" status=").append(claim.getStatus()).append('\n');
        }
        return sb.toString();
    }

    private static String buildPolicyQuery(FraudCase fraudCase) {
        return (fraudCase.getClaimedIssue() != null
                ? fraudCase.getClaimedIssue().name().replace('_', ' ').toLowerCase() + " " : "")
                + (Boolean.TRUE.equals(fraudCase.getRecognisesMerchant())
                        ? "recognised merchant dispute " : "unrecognised card-not-present transaction ")
                + fraudCase.getStatement();
    }

    static String formatPolicyContext(List<PolicyKnowledgeService.PolicyHit> hits) {
        if (hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (PolicyKnowledgeService.PolicyHit hit : hits) {
            sb.append("[chunkId=").append(hit.chunkId())
                    .append(" source=").append(hit.source())
                    .append(" section=").append(hit.section())
                    .append(" score=").append(String.format("%.2f", hit.score()))
                    .append("]\n").append(hit.text()).append("\n\n");
        }
        return sb.toString();
    }
}
