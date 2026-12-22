package com.capstone.fraudcase.application;

import com.capstone.fraudcase.agent.RulesFraudCaseAgent;
import com.capstone.fraudcase.agent.SpringAiFraudCaseAgent;
import com.capstone.fraudcase.api.dto.CaseDetailResponse;
import com.capstone.fraudcase.api.dto.CreateCaseRequest;
import com.capstone.fraudcase.api.dto.ReviewRequest;
import com.capstone.fraudcase.config.CapstoneProperties;
import com.capstone.fraudcase.domain.*;
import com.capstone.fraudcase.domain.enums.*;
import com.capstone.fraudcase.knowledge.PolicyKnowledgeService;
import com.capstone.fraudcase.langchain4j.LangChain4jFraudCaseAgent;
import com.capstone.fraudcase.persistence.*;
import com.capstone.fraudcase.tools.CaseToolContext;
import com.capstone.fraudcase.tools.EvidenceTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Coordinates persistence, processor selection and state transitions.
 * Controllers stay thin; the model never owns state.
 */
@Service
public class FraudCaseService {

    private static final Logger log = LoggerFactory.getLogger(FraudCaseService.class);

    private final FraudCaseRepository caseRepository;
    private final EvidenceItemRepository evidenceRepository;
    private final RecommendationRepository recommendationRepository;
    private final PolicyCitationRepository citationRepository;
    private final ToolTraceRepository traceRepository;
    private final HumanReviewRepository reviewRepository;
    private final AuditService auditService;
    private final CaseStateMachine stateMachine;
    private final RecommendationValidator validator;
    private final RulesFraudCaseAgent rulesAgent;
    private final SpringAiFraudCaseAgent llmAgent;
    private final LangChain4jFraudCaseAgent langChain4jAgent;
    private final CapstoneProperties properties;
    private final ObjectProvider<ChatClient> chatClientProvider;
    private final ChatMemory chatMemory;
    private final CaseMemoryService memoryService;
    private final SecureRandom random = new SecureRandom();

    public FraudCaseService(FraudCaseRepository caseRepository,
                            EvidenceItemRepository evidenceRepository,
                            RecommendationRepository recommendationRepository,
                            PolicyCitationRepository citationRepository,
                            ToolTraceRepository traceRepository,
                            HumanReviewRepository reviewRepository,
                            AuditService auditService,
                            CaseStateMachine stateMachine,
                            RecommendationValidator validator,
                            RulesFraudCaseAgent rulesAgent,
                            SpringAiFraudCaseAgent llmAgent,
                            LangChain4jFraudCaseAgent langChain4jAgent,
                            CapstoneProperties properties,
                            ObjectProvider<ChatClient> chatClientProvider,
                            ChatMemory chatMemory,
                            CaseMemoryService memoryService) {
        this.caseRepository = caseRepository;
        this.evidenceRepository = evidenceRepository;
        this.recommendationRepository = recommendationRepository;
        this.citationRepository = citationRepository;
        this.traceRepository = traceRepository;
        this.reviewRepository = reviewRepository;
        this.auditService = auditService;
        this.stateMachine = stateMachine;
        this.validator = validator;
        this.rulesAgent = rulesAgent;
        this.llmAgent = llmAgent;
        this.langChain4jAgent = langChain4jAgent;
        this.properties = properties;
        this.chatClientProvider = chatClientProvider;
        this.chatMemory = chatMemory;
        this.memoryService = memoryService;
    }

    // ---- intake ------------------------------------------------------------

    @Transactional
    public FraudCase createCase(CreateCaseRequest request) {
        Set<String> refs = new HashSet<>();
        for (CreateCaseRequest.TransactionInput txn : request.transactions()) {
            if (!refs.add(txn.transactionId())) {
                throw new IllegalArgumentException(
                        "transactionId must be unique within a case: " + txn.transactionId());
            }
        }
        FraudCase fraudCase = new FraudCase(generateCaseId());
        fraudCase.setChannel(request.channel());
        fraudCase.setReportedAt(request.reportedAt() != null ? request.reportedAt() : Instant.now());
        fraudCase.setStatement(request.statement());
        fraudCase.setCustomerRef(request.customerRef());
        fraudCase.setAccountAgeBand(request.accountAgeBand());
        fraudCase.setCustomerPresent(request.customerPresent());
        fraudCase.setRecognisesMerchant(request.claim().recognisesMerchant());
        fraudCase.setCardPossession(request.claim().cardPossession());
        fraudCase.setClaimedIssue(request.claim().claimedIssue());
        fraudCase.setContactOutcome(request.claim().contactOutcome());
        fraudCase.setClaimNote(request.claim().note());
        fraudCase.setConsentToInvestigate(request.consentToInvestigate());
        fraudCase.setAttachmentsMetadata(request.attachmentsMetadata());
        for (CreateCaseRequest.TransactionInput txn : request.transactions()) {
            TransactionClaim claim = new TransactionClaim(txn.transactionId());
            claim.setTxnTimestamp(txn.timestamp());
            claim.setAmount(txn.amount());
            claim.setCurrency(txn.currency());
            claim.setMerchant(txn.merchant());
            claim.setChannel(txn.channel());
            claim.setStatus(txn.status());
            fraudCase.addTransaction(claim);
        }
        FraudCase saved = caseRepository.save(fraudCase);
        auditService.record(saved.getCaseId(), "CASE_CREATED", ActorType.AGENT,
                "case created via " + saved.getChannel() + " with "
                        + saved.getTransactions().size() + " disputed transaction(s)");
        return saved;
    }

    private String generateCaseId() {
        for (int attempt = 0; attempt < 10; attempt++) {
            String candidate = "CASE-2026-" + String.format("%04d", random.nextInt(10000));
            if (!caseRepository.existsById(candidate)) {
                return candidate;
            }
        }
        return "CASE-2026-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    // ---- analysis ------------------------------------------------------------

    /**
     * Run the selected processing mode and persist the recommendation.
     * Idempotent: repeated calls while the case is READY_FOR_REVIEW or
     * UNDER_REVIEW return the latest persisted recommendation unchanged.
     */
    @Transactional
    public Recommendation analyze(String caseId, String modeOverride) {
        FraudCase fraudCase = requireCase(caseId);

        if (fraudCase.getState() == CaseState.READY_FOR_REVIEW
                || fraudCase.getState() == CaseState.UNDER_REVIEW) {
            Optional<Recommendation> latest =
                    recommendationRepository.findFirstByCaseIdOrderByCreatedAtDesc(caseId);
            if (latest.isPresent()) {
                log.info("analyze() idempotent hit for case {} in state {}", caseId, fraudCase.getState());
                return latest.get();
            }
        }

        ProcessingMode mode = resolveMode(modeOverride);

        // Move into ENRICHING along a legal edge.
        if (fraudCase.getState() != CaseState.ENRICHING) {
            transition(fraudCase, CaseState.ENRICHING);
        }
        caseRepository.save(fraudCase);
        auditService.record(caseId, "ANALYSIS_STARTED", ActorType.SYSTEM, "mode=" + mode);

        Set<String> tracesBefore = traceRepository.findByCaseIdOrderByCreatedAtAsc(caseId)
                .stream().map(ToolTrace::getTraceId).collect(Collectors.toSet());

        try {
            FraudCaseProcessor processor = switch (mode) {
                case RULES -> rulesAgent;
                case LLM -> llmAgent;
                case LANGCHAIN4J -> langChain4jAgent;
            };
            FraudCaseRecommendation output = processor.analyze(new FraudCaseContext(fraudCase));

            RecommendationValidator.ValidationResult validation = validator.validate(output);
            if (!validation.valid()) {
                throw new IllegalStateException(
                        "processor output failed validation: " + String.join("; ", validation.errors()));
            }

            Recommendation persisted = persistRecommendation(fraudCase, mode, output, tracesBefore);
            transition(fraudCase, persisted.getClassification() == Classification.INSUFFICIENT_EVIDENCE
                    && persisted.getMissingInformation().stream().anyMatch(m -> m.contains("transaction ledger"))
                    ? CaseState.INCOMPLETE : CaseState.READY_FOR_REVIEW);
            caseRepository.save(fraudCase);
            auditService.record(caseId, "ANALYSIS_COMPLETED", ActorType.SYSTEM,
                    "mode=%s classification=%s route=%s rules=%s".formatted(mode,
                            persisted.getClassification(), persisted.getRecommendedRoute(),
                            persisted.getRulesFired()));
            return persisted;
        } catch (Exception e) {
            log.error("analysis failed for case {}", caseId, e);
            transition(fraudCase, CaseState.ERROR);
            caseRepository.save(fraudCase);
            auditService.record(caseId, "ANALYSIS_ERROR", ActorType.SYSTEM, String.valueOf(e.getMessage()));
            throw e;
        }
    }

    private Recommendation persistRecommendation(FraudCase fraudCase, ProcessingMode mode,
                                                 FraudCaseRecommendation output, Set<String> tracesBefore) {
        Recommendation rec = new Recommendation();
        rec.setCaseId(fraudCase.getCaseId());
        rec.setMode(mode);
        rec.setClassification(Classification.valueOf(output.getClassification()));
        rec.setRecommendedRoute(RecommendedRoute.valueOf(output.getRecommendedRoute()));
        rec.setRiskLevel(RiskLevel.valueOf(output.getRiskLevel()));
        rec.setConfidence(output.getConfidence());
        // The guardrail is enforced by the platform, never trusted to the model.
        rec.setHumanReviewRequired(true);
        rec.setRationale(output.getRationale());
        rec.setEvidenceSummary(output.getEvidenceSummary());
        rec.setMissingInformation(output.getMissingInformation());
        rec.setRulesFired(output.getRulesFired());
        rec.setVersionStamp(switch (mode) {
            case RULES -> "rules-v1/seed-" + properties.getTools().getDeterministicSeed();
            case LLM -> SpringAiFraudCaseAgent.PROMPT_VERSION;
            case LANGCHAIN4J -> LangChain4jFraudCaseAgent.PROMPT_VERSION;
        });

        // Tool trace ids come from actual persisted traces — never from model claims.
        List<String> newTraceIds = traceRepository.findByCaseIdOrderByCreatedAtAsc(fraudCase.getCaseId())
                .stream().map(ToolTrace::getTraceId)
                .filter(id -> !tracesBefore.contains(id)).toList();
        rec.setToolTraceIds(newTraceIds);
        Recommendation saved = recommendationRepository.save(rec);

        if (output.getPolicyCitations() != null) {
            for (FraudCaseRecommendation.PolicyCitationDto citation : output.getPolicyCitations()) {
                double score = 0.0;
                citationRepository.save(new PolicyCitation(saved.getRecommendationId(),
                        citation.getSource(), citation.getSection(), citation.getChunkId(), score));
            }
        }
        return saved;
    }

    private ProcessingMode resolveMode(String modeOverride) {
        String mode = modeOverride != null ? modeOverride : properties.getProcessorMode();
        if ("llm".equalsIgnoreCase(mode) || "spring-ai".equalsIgnoreCase(mode)) {
            return ProcessingMode.LLM;
        }
        if ("langchain4j".equalsIgnoreCase(mode) || "lc4j".equalsIgnoreCase(mode)) {
            return ProcessingMode.LANGCHAIN4J;
        }
        return ProcessingMode.RULES;
    }

    // ---- follow-up chat ------------------------------------------------------

    /**
     * Case-scoped follow-up question. Memory is keyed by caseId and never shared.
     * Without a live model the service still answers deterministically from the
     * persisted evidence — and records both turns in memory so isolation and
     * retention behaviour are demonstrable offline.
     */
    public String chat(String caseId, String message) {
        requireCase(caseId);
        String lower = message.toLowerCase();
        Optional<Recommendation> latest =
                recommendationRepository.findFirstByCaseIdOrderByCreatedAtDesc(caseId);
        boolean langChain4jPath = latest.map(r -> r.getMode() == ProcessingMode.LANGCHAIN4J)
                .orElse("langchain4j".equalsIgnoreCase(properties.getProcessorMode())
                        || "lc4j".equalsIgnoreCase(properties.getProcessorMode()));
        if (langChain4jPath) {
            try {
                return langChain4jAgent.chat(caseId, contextualChatMessage(caseId, message, latest));
            } catch (Exception e) {
                log.info("LangChain4j chat unavailable for case {} — using deterministic reply", caseId);
                return offlineReply(caseId, message, lower);
            }
        }

        ChatClient chatClient = chatClientProvider.getIfAvailable();
        if (chatClient == null) {
            return offlineReply(caseId, message, lower);
        }
        try {
            List<EvidenceItem> evidence = evidenceRepository.findByCaseIdOrderByObservedAtAsc(caseId);
            String evidenceDigest = evidence.stream()
                    .map(e -> "- [%s/%s] %s: %s".formatted(e.getType(), e.getSeverity(), e.getName(), e.getValue()))
                    .collect(Collectors.joining("\n"));
            String recommendationDigest = latest.map(r ->
                    "classification=%s route=%s risk=%s rationale=%s".formatted(
                            r.getClassification(), r.getRecommendedRoute(), r.getRiskLevel(), r.getRationale()))
                    .orElse("no recommendation yet");

            return chatClient.prompt()
                    .system("""
                            You are the payment-fraud triage assistant. Answer the analyst's follow-up question
                            using only the case evidence and recommendation provided below. Never fabricate facts,
                            never reveal hidden reasoning, never perform or claim any financial action.
                            Persisted evidence:
                            %s
                            Latest recommendation: %s
                            """.formatted(evidenceDigest, recommendationDigest))
                    .user(message)
                    .advisors(a -> a
                            .advisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                            .param(ChatMemory.CONVERSATION_ID, caseId))
                    .call()
                    .content();
        } catch (Exception e) {
            log.info("model unavailable for chat on case {} — using deterministic reply", caseId);
            return offlineReply(caseId, message, lower);
        }
    }

    private String contextualChatMessage(String caseId, String message, Optional<Recommendation> latest) {
        List<EvidenceItem> evidence = evidenceRepository.findByCaseIdOrderByObservedAtAsc(caseId);
        String evidenceDigest = evidence.stream()
                .map(e -> "- [%s/%s] %s: %s".formatted(e.getType(), e.getSeverity(), e.getName(), e.getValue()))
                .collect(Collectors.joining("\n"));
        String recommendationDigest = latest.map(r ->
                "classification=%s route=%s risk=%s rationale=%s".formatted(
                        r.getClassification(), r.getRecommendedRoute(), r.getRiskLevel(), r.getRationale()))
                .orElse("no recommendation yet");
        return """
                Persisted evidence:
                %s

                Latest recommendation: %s

                Analyst question:
                %s
                """.formatted(evidenceDigest, recommendationDigest, message);
    }

    private String offlineReply(String caseId, String message, String lowerMessage) {
        memoryService.add(caseId, List.of(new UserMessage(message)));
        List<EvidenceItem> evidence = evidenceRepository.findByCaseIdOrderByObservedAtAsc(caseId);
        Optional<Recommendation> latest = recommendationRepository.findFirstByCaseIdOrderByCreatedAtDesc(caseId);
        String reply;
        if (lowerMessage.contains("evidence") || lowerMessage.contains("signal") || lowerMessage.contains("what did you find")) {
            reply = "Offline evidence recap: " + evidence.stream()
                    .map(e -> "%s (%s)".formatted(e.getName(), e.getSeverity()))
                    .collect(Collectors.joining(", "));
        } else if (lowerMessage.contains("route") || lowerMessage.contains("recommend") || lowerMessage.contains("classification")) {
            reply = latest.map(r -> "Offline recap: recommended route %s (%s) with risk %s; final decision remains with the human reviewer."
                    .formatted(r.getRecommendedRoute(), r.getClassification(), r.getRiskLevel()))
                    .orElse("No analysis has run for this case yet.");
        } else {
            reply = "Offline mode (no live model configured). Recorded your question in case memory. "
                    + "Ask about 'evidence' or 'route' for a deterministic recap of case " + caseId + ".";
        }
        memoryService.add(caseId, List.of(new AssistantMessage(reply)));
        auditService.record(caseId, "CASE_CHAT", ActorType.AGENT, "offline follow-up question recorded");
        return reply;
    }

    // ---- human review ----------------------------------------------------------

    @Transactional
    public HumanReview review(String caseId, ReviewRequest request) {
        FraudCase fraudCase = requireCase(caseId);
        if (fraudCase.getState() != CaseState.READY_FOR_REVIEW && fraudCase.getState() != CaseState.UNDER_REVIEW) {
            throw new IllegalStateException("case " + caseId + " is not ready for review (state "
                    + fraudCase.getState() + ")");
        }
        if (request.disposition() == Disposition.MODIFIED && request.finalRoute() == null) {
            throw new IllegalArgumentException("finalRoute is required when disposition is MODIFIED");
        }
        if (fraudCase.getState() == CaseState.READY_FOR_REVIEW) {
            transition(fraudCase, CaseState.UNDER_REVIEW);
        }
        HumanReview review = new HumanReview(caseId, request.disposition(),
                request.finalRoute(), request.reason(), request.reviewerRef());
        HumanReview saved = reviewRepository.save(review);
        if (request.disposition() == Disposition.MORE_INFO_REQUESTED) {
            transition(fraudCase, CaseState.ENRICHING); // audited reopen for more evidence
        } else {
            transition(fraudCase, CaseState.RESOLVED);
        }
        caseRepository.save(fraudCase);
        auditService.record(caseId, "REVIEW_RECORDED", ActorType.REVIEWER,
                "disposition=%s finalRoute=%s reviewer=%s".formatted(
                        request.disposition(), request.finalRoute(), request.reviewerRef()));
        return saved;
    }

    // ---- queries ---------------------------------------------------------------

    public CaseDetailResponse detail(String caseId) {
        FraudCase fraudCase = requireCase(caseId);
        List<CaseDetailResponse.RecommendationView> recommendations = new ArrayList<>();
        for (Recommendation rec : recommendationRepository.findByCaseIdOrderByCreatedAtAsc(caseId)) {
            recommendations.add(CaseDetailResponse.RecommendationView.of(rec,
                    citationRepository.findByRecommendationId(rec.getRecommendationId())));
        }
        return new CaseDetailResponse(
                fraudCase.getCaseId(), fraudCase.getState().name(), fraudCase.getChannel().name(),
                fraudCase.getCustomerRef(),
                fraudCase.getAccountAgeBand() != null ? fraudCase.getAccountAgeBand().name() : null,
                fraudCase.isCustomerPresent(), fraudCase.getStatement(),
                fraudCase.getClaimedIssue() != null ? fraudCase.getClaimedIssue().name() : null,
                fraudCase.getRecognisesMerchant(), fraudCase.getCardPossession(),
                fraudCase.getCreatedAt(), fraudCase.getUpdatedAt(),
                fraudCase.getTransactions(),
                evidenceRepository.findByCaseIdOrderByObservedAtAsc(caseId),
                recommendations,
                traceRepository.findByCaseIdOrderByCreatedAtAsc(caseId),
                reviewRepository.findByCaseIdOrderByReviewedAtAsc(caseId),
                auditService.eventsForCase(caseId));
    }

    public FraudCase requireCase(String caseId) {
        return caseRepository.findById(caseId)
                .orElseThrow(() -> new NoSuchElementException("case not found: " + caseId));
    }

    private void transition(FraudCase fraudCase, CaseState target) {
        stateMachine.assertTransition(fraudCase.getState(), target);
        fraudCase.setState(target);
    }
}
