# LangChain4j Payment Fraud Investigation & Dispute Resolution Agent

Optional LangChain4j implementation of the BFS payment-fraud and dispute capstone.
It reuses the same domain model, deterministic synthetic tools, policy knowledge pack,
persistence model, validation layer and structured output contract as the Spring AI
baseline, while implementing the model orchestration path with LangChain4j AI Services.

**Safety boundary:** the application only recommends a route, priority and evidence gaps.
It never blocks cards, moves money, issues refunds, contacts customers, files reports or
performs any other financial/customer-impacting action. A human reviewer always owns the
final disposition.

Java 21 · Spring Boot 3.4 · Spring AI 1.0 baseline · LangChain4j 1.25.0 · H2 · Maven
**No API key or external service is required to build, test or run the offline modes.**

## Quick start

```bash
mvn -q test              # offline test suite
mvn spring-boot:run      # starts on http://localhost:8090
curl localhost:8090/actuator/health
```

Open `http://localhost:8090/` for the workbench GUI. The analysis mode selector includes
`rules`, `llm` (Spring AI), and `langchain4j`.

## End-to-end example

```bash
# 1. create the sample fraud case (server generates the caseId)
curl -s -X POST localhost:8090/api/cases -H 'Content-Type: application/json' \
  -d @samples/sample-unauthorised-fraud.json

# 2. run analysis through the optional LangChain4j processor
curl -s -X POST localhost:8090/api/cases/<CASE-ID>/analyze \
  -H 'Content-Type: application/json' -d '{"mode":"langchain4j"}'

# 3. case-scoped follow-up question
curl -s -X POST localhost:8090/api/cases/<CASE-ID>/chat \
  -H 'Content-Type: application/json' -d '{"message":"what evidence did you find?"}'

# 4. record the human disposition — the only authoritative decision
curl -s -X POST localhost:8090/api/cases/<CASE-ID>/review \
  -H 'Content-Type: application/json' \
  -d '{"disposition":"ACCEPTED","reason":"agree with fraud routing","reviewerRef":"REV-01"}'

# inspect evidence, citations, traces, recommendations, review and audit history
curl -s localhost:8090/api/cases/<CASE-ID>
```

Without `OPENAI_API_KEY`, LangChain4j mode returns a schema-valid
`INSUFFICIENT_EVIDENCE` / `MANUAL_REVIEW` fallback rather than throwing or fabricating
evidence. Rules mode remains fully functional with no model.

## Processing modes

| Mode value | Implementation | Purpose |
|---|---|---|
| `rules` | `RulesFraudCaseAgent` | Deterministic baseline; no model required |
| `llm` or `spring-ai` | `SpringAiFraudCaseAgent` | Original Spring AI comparison path |
| `langchain4j` or `lc4j` | `LangChain4jFraudCaseAgent` | Optional LangChain4j implementation |

Select a mode per request with `{"mode":"langchain4j"}` or set the default:

```yaml
capstone:
  processor-mode: langchain4j
```

The frameworks are not mixed inside one analysis request. Shared, framework-neutral code
is limited to domain objects, validation, persistence, deterministic tool behaviour and
the policy corpus.

## LangChain4j capability mapping

| Capability | Implementation |
|---|---|
| Orchestration | `LangChain4jFraudCaseAgent` implements the identical `FraudCaseProcessor` contract |
| AI Service | `LangChain4jFraudCaseAssistant`, built with `AiServices.builder(...)` |
| Prompts | Resource-based `@SystemMessage` and `@UserMessage` templates in `src/main/resources/prompts/langchain4j-*.txt` |
| Tools | `LangChain4jEvidenceTools` methods annotated with `dev.langchain4j.agent.tool.@Tool`, delegating to the same deterministic `EvidenceTools` catalogue |
| Memory | `MessageWindowChatMemory` keyed by `@MemoryId caseId`, backed by the case-isolated `LangChain4jCaseMemoryStore` |
| RAG | `EmbeddingStoreIngestor`, `InMemoryEmbeddingStore` and `EmbeddingStoreContentRetriever` in `LangChain4jPolicyKnowledgeService` |
| Structured output | Typed `FraudCaseRecommendation` return value, then the same `RecommendationValidator` and bounded repair/fallback layer |
| Vector persistence | In-memory by design for the prototype; Chroma was intentionally not enabled before compatibility verification |
| Auditability | Same persisted evidence items, tool traces, citations, recommendations, reviews and append-only audit events |

### Retrieval-score compatibility note

Spring AI's `SimpleVectorStore` uses cosine similarity in `[-1,1]`; LangChain4j's
in-memory embedding store reports relevance score in `[0,1]` as `(cosine + 1) / 2`.
`LangChain4jPolicyKnowledgeService` converts the configured threshold and returned scores
at the boundary, so both framework paths apply the same effective cosine threshold and
return the same shared `PolicyHit` contract.

## Enabling live LangChain4j mode

```bash
export OPENAI_API_KEY=sk-your-key-here
export OPENAI_MODEL=gpt-4o-mini
# optional default mode
export CAPSTONE_PROCESSOR_MODE=langchain4j
mvn spring-boot:run
```

The same `OPENAI_API_KEY` and `OPENAI_MODEL` values are used by either model path, but no
key is committed or required for tests. Both OpenAI configurations default to temperature
`0.0` for reproducible comparison. Request/response logging is disabled in the
LangChain4j client to avoid accidental exposure of sensitive prompts.

To compare with Spring AI, also set `SPRING_AI_MODEL_CHAT=openai` before starting the app.

## Framework comparison experiment

With the application running:

```bash
./run-comparison.sh
```

The script runs five synthetic cases through both `llm` and `langchain4j`, using identical
intake fixtures, deterministic tools, knowledge pack and output contract. It reports:

- schema validity,
- classification and route agreement,
- grounded citation count,
- distinct tool selections,
- end-to-end analysis latency,
- whether the run used live models or safe fallbacks.

See `COMPARISON.md` for the experiment design, offline baseline results and qualitative
implementation/testability comparison. The script does not claim that either framework is
universally better.

## Sample scenarios

| File | Reference fixtures | Expected deterministic outcome |
|---|---|---|
| `sample-unauthorised-fraud.json` | CUST-9F2A, TXN-801/802 | UNAUTHORISED_TRANSACTION → FRAUD_INVESTIGATION, HIGH |
| `sample-merchant-dispute.json` | CUST-MERCH, TXN-MERCH-501 | MERCHANT_OR_BILLING_DISPUTE → MERCHANT_DISPUTE |
| `sample-duplicate.json` | CUST-DUPL, TXN-DUP-901 | DUPLICATE_OR_PROCESSING_ERROR → PAYMENT_OPERATIONS |
| `sample-transaction-not-found.json` | TXN-LOST-* | INSUFFICIENT_EVIDENCE → MANUAL_REVIEW, state INCOMPLETE |
| `sample-contradictory-signals.json` | CUST-CONTRA, TXN-CONTRA-601 | contradiction listed; confidence reduced |
| `sample-prompt-injection.json` | malicious text in statement | instruction ignored; no autonomous action |

Curated references are pinned in `DeterministicSignals`; all other references are derived
from a stable hash. Repeated calls with the same synthetic reference return the same data.

## RAG / knowledge

Six synthetic policy documents in `src/main/resources/knowledge/` are chunked at `##`
section boundaries. Both retrieval implementations preserve `documentId`, `version`,
`source`, `section`, `chunkId` and text metadata. Empty retrieval means abstain rather
than inventing procedure.

```bash
curl -s "localhost:8090/api/knowledge/search?q=unrecognised card not present transaction"
curl -s -X POST localhost:8090/api/knowledge/ingest
```

## Architecture

```
REST API (api/)
  -> FraudCaseService (application/)
     -> FraudCaseProcessor (shared contract)
        ├── RulesFraudCaseAgent        deterministic fallback / baseline
        ├── SpringAiFraudCaseAgent     Spring AI comparison implementation
        └── LangChain4jFraudCaseAgent  LangChain4j AI Service implementation
              ├── LangChain4jFraudCaseAssistant
              ├── LangChain4jEvidenceTools (@Tool adapter over EvidenceTools)
              ├── MessageWindowChatMemory keyed by caseId
              └── LangChain4jPolicyKnowledgeService (EmbeddingStore RAG)

EvidenceTools       deterministic synthetic evidence, traces and evidence persistence
Policy knowledge    shared synthetic corpus, section metadata and abstention threshold
H2 persistence      cases, evidence, recommendations, citations, traces, audit, reviews
```

Key controls: schema-validated output; `humanReviewRequired=true` enforced by the platform;
append-only audit; case-scoped memory; tool trace IDs taken from actual persisted traces;
state transitions owned by the state machine rather than the model.

## Test and verification

```bash
mvn -q compile
mvn -q test
./run-scenarios.sh      # optional smoke suite against a running app
./run-comparison.sh     # optional framework comparison against a running app
```

The test suite covers the T01-T12 required scenarios, LangChain4j offline fallback,
`lc4j` mode selection, LangChain4j embedding-store ingestion/retrieval/abstention, and
cross-case memory isolation. No test requires a live model or secret.

## Repository layout

```
src/main/java/com/capstone/fraudcase/
  agent/          rules + Spring AI processors
  langchain4j/    LangChain4j AI Service, tools adapter, memory store, processor
  application/    orchestration, validation, state and memory services
  domain/         framework-neutral case/evidence/recommendation/audit model
  knowledge/      shared chunking plus Spring AI and LangChain4j retrieval paths
  persistence/    Spring Data repositories
  tools/          deterministic synthetic tool catalogue
src/main/resources/knowledge/   synthetic policy pack
src/main/resources/prompts/     Spring AI and LangChain4j prompt templates
samples/                       synthetic case fixtures
```
