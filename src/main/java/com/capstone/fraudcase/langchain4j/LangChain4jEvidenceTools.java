package com.capstone.fraudcase.langchain4j;

import com.capstone.fraudcase.knowledge.LangChain4jPolicyKnowledgeService;
import com.capstone.fraudcase.knowledge.PolicyKnowledgeService;
import com.capstone.fraudcase.tools.EvidenceTools;
import com.capstone.fraudcase.tools.dto.CaseSla;
import com.capstone.fraudcase.tools.dto.CustomerRiskSignals;
import com.capstone.fraudcase.tools.dto.DeviceGeoSignals;
import com.capstone.fraudcase.tools.dto.MerchantRiskSignals;
import com.capstone.fraudcase.tools.dto.PriorDisputesSummary;
import com.capstone.fraudcase.tools.dto.TransactionDetails;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * LangChain4j-facing registration adapter for the same approved deterministic
 * tool catalogue used by rules and Spring AI modes. All business behaviour,
 * evidence persistence and trace recording remain in {@link EvidenceTools};
 * this class only supplies LangChain4j tool metadata and uses the LangChain4j
 * embedding-store retrieval path for policy evidence.
 */
@Component
public class LangChain4jEvidenceTools {

    private final EvidenceTools delegate;
    private final LangChain4jPolicyKnowledgeService policyKnowledgeService;

    public LangChain4jEvidenceTools(EvidenceTools delegate,
                                    LangChain4jPolicyKnowledgeService policyKnowledgeService) {
        this.delegate = delegate;
        this.policyKnowledgeService = policyKnowledgeService;
    }

    @Tool("Retrieve status, channel, authentication outcome and timeline for a disputed transaction reference.")
    public TransactionDetails getTransactionDetails(
            @P("The masked transaction reference, e.g. TXN-801") String transactionRef) {
        return delegate.getTransactionDetails(transactionRef);
    }

    @Tool("Return account-age band and behavioural anomaly signals for a masked customer reference.")
    public CustomerRiskSignals getCustomerRiskSignals(
            @P("The masked customer reference, e.g. CUST-9F2A") String customerRef) {
        return delegate.getCustomerRiskSignals(customerRef);
    }

    @Tool("Compare the current device and location with the customer's recent known patterns.")
    public DeviceGeoSignals checkDeviceAndGeoSignals(
            @P("The masked customer reference") String customerRef,
            @P("The masked transaction reference") String transactionRef) {
        return delegate.checkDeviceAndGeoSignals(customerRef, transactionRef);
    }

    @Tool("Return training-only merchant profile indicators: category, dispute-rate band and risk flags.")
    public MerchantRiskSignals getMerchantRiskSignals(
            @P("The masked merchant reference, e.g. MRC-STREAM-14") String merchantRef) {
        return delegate.getMerchantRiskSignals(merchantRef);
    }

    @Tool("Summarise recent dispute frequency and outcomes for a customer as aggregate counts.")
    public PriorDisputesSummary getPriorDisputes(
            @P("The masked customer reference") String customerRef) {
        return delegate.getPriorDisputes(customerRef);
    }

    @Tool("Calculate target handling time and queue for a route and risk level.")
    public CaseSla calculateCaseSla(
            @P("Recommended route, e.g. FRAUD_INVESTIGATION") String route,
            @P("Risk level, e.g. HIGH") String riskLevel) {
        return delegate.calculateCaseSla(route, riskLevel);
    }

    @Tool("Persist an append-only audit event for an important action. Returns the event id and timestamp.")
    public Map<String, String> saveAuditEvent(
            @P("Event type, e.g. ANALYSIS_NOTE") String eventType,
            @P("Short non-sensitive summary of the event") String summary) {
        return delegate.saveAuditEvent(eventType, summary);
    }

    @Tool("Search approved policy documents for procedure guidance relevant to a query. Returns matching chunks with source, section, chunk id and similarity score.")
    public List<PolicyKnowledgeService.PolicyHit> retrievePolicyEvidence(
            @P("Natural-language query describing the dispute situation") String query) {
        return delegate.recordPolicyRetrieval(query, policyKnowledgeService.search(query));
    }
}
