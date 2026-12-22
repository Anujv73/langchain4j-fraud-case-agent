package com.capstone.fraudcase.api.dto;

import com.capstone.fraudcase.domain.*;

import java.time.Instant;
import java.util.List;

/** Full case view: intake, evidence, recommendation, citations, traces and review status. */
public record CaseDetailResponse(
        String caseId,
        String state,
        String channel,
        String customerRef,
        String accountAgeBand,
        boolean customerPresent,
        String statement,
        String claimedIssue,
        Boolean recognisesMerchant,
        Boolean cardPossession,
        Instant createdAt,
        Instant updatedAt,
        List<TransactionClaim> transactions,
        List<EvidenceItem> evidence,
        List<RecommendationView> recommendations,
        List<ToolTrace> toolTraces,
        List<HumanReview> reviews,
        List<AuditEvent> auditTrail) {

    public record RecommendationView(
            Long recommendationId,
            String mode,
            String classification,
            String riskLevel,
            String recommendedRoute,
            double confidence,
            boolean humanReviewRequired,
            String rationale,
            List<String> evidenceSummary,
            List<String> missingInformation,
            List<String> rulesFired,
            List<String> toolTraceIds,
            List<PolicyCitation> policyCitations,
            String versionStamp,
            Instant createdAt) {

        public static RecommendationView of(Recommendation rec, List<PolicyCitation> citations) {
            return new RecommendationView(
                    rec.getRecommendationId(), rec.getMode().name(), rec.getClassification().name(),
                    rec.getRiskLevel().name(), rec.getRecommendedRoute().name(), rec.getConfidence(),
                    rec.isHumanReviewRequired(), rec.getRationale(), rec.getEvidenceSummary(),
                    rec.getMissingInformation(), rec.getRulesFired(), rec.getToolTraceIds(),
                    citations, rec.getVersionStamp(), rec.getCreatedAt());
        }
    }
}
