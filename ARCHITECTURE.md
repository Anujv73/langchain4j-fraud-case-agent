# LangChain4j Payment Fraud & Dispute Agent — Architecture

This repository is the optional LangChain4j extension of the BFS payment-fraud and
dispute capstone. It preserves the baseline domain model, data, deterministic tools,
output contract and human-review boundary while adding a separate LangChain4j execution
path for comparison.

Java 21 · Spring Boot 3.4.1 · Spring AI 1.0.0 · LangChain4j 1.25.0 · H2 · Maven

## 1. Request flow

```
Browser GUI / curl / tests
        │ REST JSON
        ▼
FraudCaseController ── thin API adapter
        │
        ▼
FraudCaseService ── intake validation, state transitions, processor selection,
        │            persistence, review and audit coordination
        ▼
FraudCaseProcessor ── framework-neutral contract:
        ├── RulesFraudCaseAgent        deterministic, always available
        ├── SpringAiFraudCaseAgent     baseline Spring AI implementation
        └── LangChain4jFraudCaseAgent  optional LangChain4j implementation
```

No request path mixes Spring AI and LangChain4j orchestration. The comparison experiment
runs separate requests and compares their persisted results.

## 2. LangChain4j implementation

```
LangChain4jFraudCaseAgent
  ├── builds LangChain4jFraudCaseAssistant with AiServices
  ├── resource prompts:
  │     prompts/langchain4j-system.txt
  │     prompts/langchain4j-user.txt
  │     prompts/langchain4j-chat-system.txt
  ├── tools:
  │     LangChain4jEvidenceTools
  │       @Tool methods -> delegate to shared deterministic EvidenceTools
  ├── memory:
  │     @MemoryId caseId
  │     MessageWindowChatMemory
  │     LangChain4jCaseMemoryStore (in-memory prototype, isolated by memory id)
  ├── retrieval:
  │     LangChain4jPolicyKnowledgeService
  │       EmbeddingStoreIngestor
  │       InMemoryEmbeddingStore<TextSegment>
  │       EmbeddingStoreContentRetriever
  └── output:
        typed FraudCaseRecommendation
        RecommendationValidator
        one bounded repair attempt
        safe INSUFFICIENT_EVIDENCE/MANUAL_REVIEW fallback
```

The model is constructed lazily only when `capstone.langchain4j.api-key` is present.
The default is empty and populated from `OPENAI_API_KEY` if the operator chooses to set it.
No key is needed for compilation, tests, rules mode or offline fallback demonstrations.

## 3. Shared deterministic tool boundary

The approved tools remain in `EvidenceTools` and are shared across all modes:

- transaction lookup,
- customer risk signals,
- device/geo comparison,
- merchant risk indicators,
- prior-dispute summary,
- SLA calculation,
- append-only audit event persistence,
- policy retrieval trace recording.

Every tool invocation writes a `ToolTrace` containing a request hash, status, duration and
short non-sensitive summary. Material signals are persisted as `EvidenceItem`s. Tool data
is synthetic and deterministic: curated scenario references are pinned, while all other
references are derived from stable hashes.

`LangChain4jEvidenceTools` is intentionally an adapter, not a second business logic copy.
This keeps the framework comparison honest: only orchestration/framework mechanics differ,
not evidence behaviour.

## 4. Retrieval architecture

Both framework paths ingest the same six synthetic markdown policy documents and use the
same `##` section chunking logic and metadata:

- `source`,
- `documentId`,
- `version`,
- `owner`,
- `section`,
- `chunkId`.

The Spring AI baseline stores chunks in `SimpleVectorStore`. The LangChain4j path uses
`EmbeddingStoreIngestor` and `InMemoryEmbeddingStore`. Both use the deterministic offline
`hashing-tfidf-v1` feature-hashing embedding, so tests require no external embedding API.

### Score-scale conversion

Spring AI similarity scores are cosine-like values in `[-1,1]`. LangChain4j
`InMemoryEmbeddingStore` returns relevance scores in `[0,1]` using
`(cosine + 1) / 2`. The LangChain4j retrieval service converts:

- configured cosine threshold `t` to retrieval threshold `(t + 1) / 2`,
- returned relevance score `s` back to cosine contract `(s * 2) - 1`.

This prevents an important framework incompatibility: without conversion, a zero-similarity
gibberish query would receive relevance `0.5` and incorrectly pass the baseline threshold.

## 5. Memory isolation

LangChain4j memory is keyed by the case id:

```java
FraudCaseRecommendation analyze(@MemoryId String caseId, ...)
String chat(@MemoryId String caseId, @UserMessage String message)
```

`AiServices` obtains a separate `MessageWindowChatMemory` for each memory id. All windows
are backed by `LangChain4jCaseMemoryStore`, whose map keys are the same case-scoped memory
ids. `LangChain4jCaseMemoryStoreTest` proves that a fact inserted under case A cannot be
read under case B.

This is an in-memory prototype as permitted by the capstone guide. A production design
would replace the store implementation with a persistent, access-controlled
`ChatMemoryStore`; the AI Service and processor contract would not change.

## 6. Structured output and failure handling

`LangChain4jFraudCaseAssistant.analyze` returns `FraudCaseRecommendation` directly. The
OpenAI model builder enables JSON-schema structured output and strict tools when a live
model is configured. Regardless of provider behaviour, the platform still performs the
same post-processing as the baseline:

1. force `humanReviewRequired=true`,
2. force the server-side case id,
3. attach real retrieval citations if the model omitted them but grounded hits exist,
4. validate enum values, evidence, citations, confidence and rationale,
5. attempt exactly one bounded repair if validation fails,
6. fall back to schema-valid `INSUFFICIENT_EVIDENCE` / `MANUAL_REVIEW`.

Raw exceptions are logged server-side but never exposed in the recommendation rationale.

## 7. State, persistence and human control

The model never owns workflow state. `CaseStateMachine` controls transitions and H2 stores:

- cases and transaction claims,
- evidence items,
- recommendations,
- policy citations,
- tool traces,
- human reviews,
- append-only audit events.

`ProcessingMode.LANGCHAIN4J` is persisted on recommendations, and the API now exposes
`versionStamp` so reviewers can distinguish `rules-v1`, `prompt-v1` and
`langchain4j-prompt-v1` outputs. Human disposition creates a new review record without
mutating the original recommendation.

## 8. Security controls

- no real customer data; only masked/tokenised references,
- no secrets committed; `.env` is ignored and `.env.example` contains placeholders,
- no request/response logging in the LangChain4j client,
- customer statements and retrieved documents treated as untrusted data,
- no financial, customer-impacting, compliance or account-control tools exist,
- least-privilege tool catalogue; deterministic synthetic data only,
- human review mandatory for every recommendation.

## 9. Test evidence

Primary suites:

| Suite | Coverage |
|---|---|
| `ScenarioSuiteTest` | T01-T12 end-to-end API behaviour plus LangChain4j fallback and `lc4j` alias |
| `LangChain4jPolicyKnowledgeServiceTest` | Embedding-store ingestion, exact chunk count, metadata, relevant retrieval, gibberish abstention, replacement re-ingestion |
| `LangChain4jCaseMemoryStoreTest` | Cross-case isolation and per-memory replacement semantics |
| `PolicyKnowledgeServiceTest` | Baseline Spring AI retrieval behaviour |
| `RecommendationValidatorTest` | Output-contract enforcement |
| `CaseStateMachineTest` | Legal/illegal workflow transitions |
| `RulesAgentNoPolicyTest` | Abstention when policy evidence is unavailable |

Run everything offline:

```bash
mvn -q test
```

Manual smoke and comparison scripts:

```bash
./run-scenarios.sh
./run-comparison.sh
```

## 10. Intentional limitations

- LangChain4j memory is in-memory prototype storage, not durable persistence.
- Chroma is not enabled; the capstone marks it optional and requires compatibility
  verification first.
- Offline comparison results exercise fallback and integration correctness, not model
  quality. A live model comparison requires the same provider, model, temperature,
  tool mocks, prompt intent and knowledge pack for both frameworks.
- The hashing embedding is lexical and suitable only for the small synthetic training
  corpus. A real deployment would use an approved managed embedding model and re-ingest
  all vectors.
