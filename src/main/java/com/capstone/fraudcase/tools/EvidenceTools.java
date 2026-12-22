package com.capstone.fraudcase.tools;

import com.capstone.fraudcase.domain.EvidenceItem;
import com.capstone.fraudcase.domain.ToolTrace;
import com.capstone.fraudcase.domain.enums.EvidenceType;
import com.capstone.fraudcase.domain.enums.Severity;
import com.capstone.fraudcase.knowledge.PolicyKnowledgeService;
import com.capstone.fraudcase.persistence.EvidenceItemRepository;
import com.capstone.fraudcase.persistence.ToolTraceRepository;
import com.capstone.fraudcase.tools.dto.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The approved tool catalogue. Every method:
 *  - returns deterministic synthetic data (see {@link DeterministicSignals}),
 *  - records an append-only {@link ToolTrace} with request hash and timing,
 *  - persists material signals as {@link EvidenceItem}s with provenance.
 *
 * The same methods back the rules engine (plain Java calls) and the LLM
 * agent (Spring AI tool calling), so traces are uniform across modes.
 */
@Component
public class EvidenceTools {

    private static final Logger log = LoggerFactory.getLogger(EvidenceTools.class);

    private final DeterministicSignals signals;
    private final ToolTraceRepository traceRepository;
    private final EvidenceItemRepository evidenceRepository;
    private final PolicyKnowledgeService policyKnowledgeService;
    private final com.capstone.fraudcase.application.AuditService auditService;

    public EvidenceTools(DeterministicSignals signals,
                         ToolTraceRepository traceRepository,
                         EvidenceItemRepository evidenceRepository,
                         PolicyKnowledgeService policyKnowledgeService,
                         com.capstone.fraudcase.application.AuditService auditService) {
        this.signals = signals;
        this.traceRepository = traceRepository;
        this.evidenceRepository = evidenceRepository;
        this.policyKnowledgeService = policyKnowledgeService;
        this.auditService = auditService;
    }

    private <T> T traced(String toolName, String requestKey, Supplier<T> computation,
                         Function<T, String> summariser) {
        long start = System.nanoTime();
        String status = "OK";
        T result = null;
        try {
            result = computation.get();
            return result;
        } catch (RuntimeException e) {
            status = "ERROR";
            throw e;
        } finally {
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            String summary = result != null && status.equals("OK")
                    ? truncate(summariser.apply(result), 500) : "tool invocation failed";
            ToolTrace trace = new ToolTrace(
                    "tool-" + UUID.randomUUID().toString().substring(0, 8),
                    CaseToolContext.currentCaseId(), toolName,
                    DeterministicSignals.sha256(toolName + "|" + requestKey).substring(0, 16),
                    status, durationMs, summary);
            traceRepository.save(trace);
            log.debug("tool {} case={} status={} durationMs={}", toolName,
                    trace.getCaseId(), status, durationMs);
        }
    }

    private static String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    private void evidence(EvidenceType type, String name, String value, Severity severity, String source) {
        evidenceRepository.save(new EvidenceItem(
                CaseToolContext.currentCaseId(), type, name, value, severity, source));
    }

    // ---- approved tools ---------------------------------------------------

    @Tool(description = "Retrieve status, channel, authentication outcome and timeline for a disputed transaction reference.")
    public TransactionDetails getTransactionDetails(
            @ToolParam(description = "The masked transaction reference, e.g. TXN-801") String transactionRef) {
        return traced("getTransactionDetails", transactionRef,
                () -> {
                    TransactionDetails details = signals.transactionDetails(transactionRef, null, null);
                    if (details.found()) {
                        evidence(EvidenceType.TRANSACTION, "transaction-found",
                                details.status() + " " + details.channel() + " amount " + details.amount()
                                        + " auth=" + details.authenticationOutcome(),
                                Severity.INFO, details.provenance());
                        if (details.duplicateFingerprintSuspected()) {
                            evidence(EvidenceType.TRANSACTION, "duplicate-fingerprint",
                                    details.timelineSummary(), Severity.HIGH, details.provenance());
                        }
                        if ("NONE".equals(details.authenticationOutcome())) {
                            evidence(EvidenceType.TRANSACTION, "no-authentication-challenge",
                                    "No authentication challenge outcome recorded for this transaction.",
                                    Severity.MEDIUM, details.provenance());
                        }
                    } else {
                        evidence(EvidenceType.TRANSACTION, "transaction-not-found",
                                details.timelineSummary(), Severity.HIGH, details.provenance());
                    }
                    return details;
                },
                d -> d.found()
                        ? "found status=%s auth=%s duplicate=%s".formatted(d.status(), d.authenticationOutcome(), d.duplicateFingerprintSuspected())
                        : "not found");
    }

    @Tool(description = "Return account-age band and behavioural anomaly signals for a masked customer reference.")
    public CustomerRiskSignals getCustomerRiskSignals(
            @ToolParam(description = "The masked customer reference, e.g. CUST-9F2A") String customerRef) {
        return traced("getCustomerRiskSignals", customerRef,
                () -> {
                    CustomerRiskSignals result = signals.customerRisk(customerRef);
                    for (CustomerRiskSignals.Signal s : result.signals()) {
                        evidence(EvidenceType.CUSTOMER_RISK, s.name().toLowerCase().replace('_', '-'),
                                s.detail(), Severity.valueOf(s.severity()), result.provenance());
                    }
                    return result;
                },
                r -> "%d behavioural signals".formatted(r.signals().size()));
    }

    @Tool(description = "Compare the current device and location with the customer's recent known patterns.")
    public DeviceGeoSignals checkDeviceAndGeoSignals(
            @ToolParam(description = "The masked customer reference") String customerRef,
            @ToolParam(description = "The masked transaction reference") String transactionRef) {
        return traced("checkDeviceAndGeoSignals", customerRef + "|" + transactionRef,
                () -> {
                    DeviceGeoSignals result = signals.deviceGeo(customerRef, transactionRef);
                    if (result.newDevice()) {
                        evidence(EvidenceType.DEVICE_GEO, "new-device",
                                "First-seen device used for this transaction.", Severity.HIGH, result.provenance());
                    }
                    if (result.impossibleTravel()) {
                        evidence(EvidenceType.DEVICE_GEO, "geo-anomaly",
                                "Impossible-travel anomaly: %d km from recent activity.".formatted(result.distanceKm()),
                                Severity.HIGH, result.provenance());
                    } else if (result.geoAnomaly()) {
                        evidence(EvidenceType.DEVICE_GEO, "geo-anomaly",
                                "Location %d km inconsistent with recent activity.".formatted(result.distanceKm()),
                                Severity.MEDIUM, result.provenance());
                    }
                    if (!result.newDevice() && !result.geoAnomaly()) {
                        evidence(EvidenceType.DEVICE_GEO, "device-and-geo-consistent",
                                result.detail(), Severity.INFO, result.provenance());
                    }
                    if (result.detail() != null && result.detail().startsWith("CONTRADICTION")) {
                        evidence(EvidenceType.DEVICE_GEO, "contradictory-signals",
                                result.detail(), Severity.MEDIUM, result.provenance());
                    }
                    return result;
                },
                r -> "newDevice=%s distanceKm=%d impossibleTravel=%s".formatted(r.newDevice(), r.distanceKm(), r.impossibleTravel()));
    }

    @Tool(description = "Return training-only merchant profile indicators: category, dispute-rate band and risk flags.")
    public MerchantRiskSignals getMerchantRiskSignals(
            @ToolParam(description = "The masked merchant reference, e.g. MRC-STREAM-14") String merchantRef) {
        return traced("getMerchantRiskSignals", merchantRef,
                () -> {
                    MerchantRiskSignals result = signals.merchantRisk(merchantRef);
                    Severity severity = switch (result.priorDisputeRateBand()) {
                        case "HIGH" -> Severity.HIGH;
                        case "MEDIUM" -> Severity.MEDIUM;
                        default -> Severity.INFO;
                    };
                    evidence(EvidenceType.MERCHANT, "merchant-dispute-rate-" + result.priorDisputeRateBand().toLowerCase(),
                            "Merchant category %s, dispute-rate band %s, flags %s"
                                    .formatted(result.category(), result.priorDisputeRateBand(), result.riskFlags()),
                            severity, result.provenance());
                    return result;
                },
                r -> "category=%s band=%s flags=%s".formatted(r.category(), r.priorDisputeRateBand(), r.riskFlags()));
    }

    @Tool(description = "Summarise recent dispute frequency and outcomes for a customer as aggregate counts.")
    public PriorDisputesSummary getPriorDisputes(
            @ToolParam(description = "The masked customer reference") String customerRef) {
        return traced("getPriorDisputes", customerRef,
                () -> {
                    PriorDisputesSummary result = signals.priorDisputes(customerRef);
                    Severity severity = result.count90Days() >= 3 ? Severity.MEDIUM : Severity.INFO;
                    evidence(EvidenceType.PRIOR_DISPUTES, "prior-dispute-frequency",
                            "30d=%d, 90d=%d, 12m=%d".formatted(result.count30Days(), result.count90Days(), result.count12Months()),
                            severity, result.provenance());
                    return result;
                },
                r -> "30d=%d 90d=%d 12m=%d".formatted(r.count30Days(), r.count90Days(), r.count12Months()));
    }

    @Tool(description = "Calculate target handling time and queue for a route and risk level.")
    public CaseSla calculateCaseSla(
            @ToolParam(description = "Recommended route, e.g. FRAUD_INVESTIGATION") String route,
            @ToolParam(description = "Risk level, e.g. HIGH") String riskLevel) {
        return traced("calculateCaseSla", route + "|" + riskLevel,
                () -> {
                    CaseSla result = signals.caseSla(route, riskLevel);
                    evidence(EvidenceType.SLA, "case-sla",
                            result.explanation() + " Target: " + result.targetDateTime(),
                            Severity.INFO, result.provenance());
                    return result;
                },
                r -> "queue=%s target=%s".formatted(r.queue(), r.targetDateTime()));
    }

    @Tool(description = "Persist an append-only audit event for an important action. Returns the event id and timestamp.")
    public java.util.Map<String, String> saveAuditEvent(
            @ToolParam(description = "Event type, e.g. ANALYSIS_NOTE") String eventType,
            @ToolParam(description = "Short non-sensitive summary of the event") String summary) {
        return traced("saveAuditEvent", eventType,
                () -> {
                    var event = auditService.record(CaseToolContext.currentCaseId(),
                            eventType, com.capstone.fraudcase.domain.enums.ActorType.SYSTEM, summary);
                    return java.util.Map.of(
                            "eventId", String.valueOf(event.getEventId()),
                            "timestamp", event.getTimestamp().toString());
                },
                r -> "eventId=" + r.get("eventId"));
    }

    @Tool(description = "Search approved policy documents for procedure guidance relevant to a query. Returns matching chunks with source, section, chunk id and similarity score.")
    public List<PolicyKnowledgeService.PolicyHit> retrievePolicyEvidence(
            @ToolParam(description = "Natural-language query describing the dispute situation") String query) {
        return recordPolicyRetrieval(query, policyKnowledgeService.search(query));
    }

    /**
     * Records a policy retrieval in the same trace/evidence format regardless of
     * which framework-specific embedding store produced the hits.
     */
    public List<PolicyKnowledgeService.PolicyHit> recordPolicyRetrieval(
            String query, List<PolicyKnowledgeService.PolicyHit> hits) {
        return traced("retrievePolicyEvidence", query,
                () -> {
                    if (hits.isEmpty()) {
                        evidence(EvidenceType.POLICY, "no-policy-evidence",
                                "No policy chunk above the similarity threshold for query: " + truncate(query, 120),
                                Severity.MEDIUM, "policy-knowledge-service");
                    }
                    return hits;
                },
                h -> "%d policy chunks above threshold".formatted(h.size()));
    }
}
