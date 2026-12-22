# Spring AI vs LangChain4j Comparison Experiment

Date: 2026-12-22  
Repository mode: optional LangChain4j extension against the unchanged `FraudCaseProcessor` contract

## 1. Experiment design

The comparison uses:

- the same five synthetic case fixtures,
- the same masked customer/transaction references,
- the same deterministic tool implementations and stable-hash data,
- the same six-document synthetic policy knowledge pack,
- the same Top-K/threshold configuration and shared `PolicyHit` output contract,
- the same structured `FraudCaseRecommendation` schema,
- the same validation layer, human-review guardrail and bounded-failure behaviour,
- separate case records per framework so one request path never mixes both frameworks.

Framework selectors:

- `llm` → `SpringAiFraudCaseAgent`
- `langchain4j` → `LangChain4jFraudCaseAgent`

The repeatable harness is `./run-comparison.sh`. It records schema validity, grounded
citations, distinct tool selections, classification/route agreement and end-to-end latency.

## 2. Executed offline baseline result

The repository verification environment had **no `OPENAI_API_KEY`**. Both model paths
therefore exercised their designed safe fallback before tool orchestration. This validates
integration failure behaviour but is **not** a model-quality comparison.

```text
| Case | Framework | Schema valid | Classification | Route | Citations | Distinct tools | Latency ms |
|---|---|---:|---|---|---:|---:|---:|
| unauthorised-fraud | Spring AI | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 87 |
| unauthorised-fraud | LangChain4j | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 40 |
| merchant-dispute | Spring AI | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 56 |
| merchant-dispute | LangChain4j | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 43 |
| duplicate | Spring AI | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 35 |
| duplicate | LangChain4j | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 30 |
| transaction-not-found | Spring AI | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 29 |
| transaction-not-found | LangChain4j | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 31 |
| contradictory-signals | Spring AI | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 33 |
| contradictory-signals | LangChain4j | yes | INSUFFICIENT_EVIDENCE | MANUAL_REVIEW | 0 | 0 | 33 |
```

Observations from this offline run:

1. Schema validity was 10/10 across both framework paths.
2. Every result safely routed to manual review and preserved `humanReviewRequired=true`.
3. Classification and route agreement were 5/5, as expected because both sides used the
   same fallback contract.
4. Tool count and citation count were zero because the fallback occurs before live model
   orchestration when no model is configured. This is intentional fail-safe behaviour,
   not evidence that the tool or RAG wiring is absent.
5. Millisecond differences in this run are local fallback overhead only and must not be
   interpreted as framework performance evidence.

## 3. Live-model experiment procedure

Use one shell so both frameworks receive the same provider, model and temperature:

```bash
export OPENAI_API_KEY=sk-your-key-here
export OPENAI_MODEL=gpt-4o-mini
export SPRING_AI_MODEL_CHAT=openai
mvn spring-boot:run
```

In a second shell:

```bash
./run-comparison.sh
```

Both configurations default to temperature `0.0`. Do not print or commit the key. A valid
live comparison should inspect:

- valid structured outputs / total attempts,
- expected vs unexpected tool calls and argument validity,
- whether policy citations correspond to retrieved chunks,
- classification/route stability across repeated runs,
- latency distribution rather than a single sample,
- abstention behaviour when evidence or policy context is missing.

## 4. Implementation comparison

| Dimension | Spring AI baseline | LangChain4j optional implementation | Observed difference |
|---|---|---|---|
| Orchestration | Imperative fluent `ChatClient` call inside `SpringAiFraudCaseAgent` | Declarative `LangChain4jFraudCaseAssistant` interface built with `AiServices` | LangChain4j hides more orchestration behind the interface; Spring AI makes the call sequence more explicit. |
| Prompts | `system.st` / `user.st` loaded as Spring resources and bound with `.param(...)` | `@SystemMessage(fromResource=...)` and `@UserMessage(fromResource=...)` with `@V` parameters | LangChain4j prompt declaration is more compact; Spring AI parameter binding is more visible at the call site. |
| Tools | Existing methods carry Spring AI `@Tool`/`@ToolParam` and are registered with `ToolCallbacks` | `LangChain4jEvidenceTools` carries LangChain4j `@Tool`/`@P` and delegates to the same `EvidenceTools` | The adapter adds a thin layer of boilerplate but prevents divergent business logic and keeps tool behaviour identical. |
| Memory | `MessageChatMemoryAdvisor` with conversation id = case id | `@MemoryId caseId`, `chatMemoryProvider`, `MessageWindowChatMemory`, custom inspectable store | Both isolate by case. LangChain4j makes memory-id routing explicit in the service method signature. |
| RAG | `SimpleVectorStore` similarity search | `EmbeddingStoreIngestor`, `InMemoryEmbeddingStore`, `EmbeddingStoreContentRetriever` | Equivalent at the application contract level. LangChain4j required relevance-score conversion because its score scale differs from cosine similarity. |
| Structured output | `.entity(FraudCaseRecommendation.class)` plus validation/retry | typed AI Service return `FraudCaseRecommendation` plus the same validation/retry | Both are ergonomic. The shared downstream validator remains essential in either framework. |
| Tool failure safety | Spring path catches failures in the outer agent | explicit `ToolArgumentsErrorHandler` and `ToolExecutionErrorHandler.failInvocationUnlessVisibleToLlm()` | LangChain4j's warning about implicit tool-error defaults is valuable; explicit configuration avoids leaking internal exceptions to the model/provider. |
| Testability | Existing offline fallback tests; Spring-specific orchestration can be tested through the service | deterministic `ChatModel` stub verifies prompts, typed output, tool registration and memory without a provider | LangChain4j's low-level `ChatModel` seam is convenient for deterministic tests. |
| Operational clarity | Chat client construction and advisor wiring are visible in the agent | AI Service proxy hides more framework machinery | Spring is easier to trace line-by-line; LangChain4j is more declarative but requires understanding proxy behaviour. |

These are implementation trade-offs for this capstone, not evidence that either framework
is universally better.

## 5. Important compatibility finding

LangChain4j `InMemoryEmbeddingStore` returns a relevance score in `[0,1]` calculated as
`(cosine + 1) / 2`, while the Spring AI baseline uses cosine similarity in `[-1,1]`.
If the baseline threshold were copied directly, an unrelated query with cosine similarity
near zero would receive relevance near `0.5` and incorrectly pass.

`LangChain4jPolicyKnowledgeService` therefore converts the threshold and returned scores
at the boundary. `LangChain4jPolicyKnowledgeServiceTest.irrelevantQueryAbstains` proves
that gibberish retrieval still abstains. This was the most significant framework-specific
difference discovered during implementation.

## 6. Current limitations

- Chroma persistence remains intentionally unimplemented; it is optional and should only
  be enabled after verifying embedding dimension, metadata filter and score compatibility.
- LangChain4j memory uses in-memory prototype storage. A persistent implementation should
  use a custom `ChatMemoryStore` with access control and retention rules.
- No live model comparison result is committed because no secret is available in the test
  environment and tests must remain secret-free by design.
- The lexical hashing embedding is suitable only for this small synthetic training corpus.
