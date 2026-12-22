#!/usr/bin/env bash
# Runs five synthetic cases through the Spring AI and LangChain4j processor paths.
# Usage: ./run-comparison.sh [base-url]   (default http://localhost:8090)
set -euo pipefail
cd "$(dirname "$0")"
BASE="${1:-http://localhost:8090}"

python3 - "$BASE" <<'PY'
import json
import os
import pathlib
import sys
import time
import urllib.error
import urllib.request

base = sys.argv[1].rstrip('/')
fixtures = [
    ("unauthorised-fraud", "sample-unauthorised-fraud.json"),
    ("merchant-dispute", "sample-merchant-dispute.json"),
    ("duplicate", "sample-duplicate.json"),
    ("transaction-not-found", "sample-transaction-not-found.json"),
    ("contradictory-signals", "sample-contradictory-signals.json"),
]
modes = [("llm", "Spring AI"), ("langchain4j", "LangChain4j")]


def post(path, payload):
    request = urllib.request.Request(
        base + path,
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.loads(response.read().decode())


def analyze(fixture, mode):
    body = json.loads((pathlib.Path("samples") / fixture).read_text())
    created = post("/api/cases", body)
    case_id = created["caseId"]
    started = time.perf_counter()
    detail = post(f"/api/cases/{case_id}/analyze", {"mode": mode})
    latency_ms = round((time.perf_counter() - started) * 1000)
    rec = detail["recommendations"][-1]
    required = ["classification", "recommendedRoute", "riskLevel", "confidence", "rationale"]
    schema_valid = all(key in rec for key in required) and rec.get("humanReviewRequired") is True
    tools = sorted({trace.get("toolName", "?") for trace in detail.get("toolTraces", [])})
    return {
        "caseId": case_id,
        "detail": detail,
        "rec": rec,
        "schema": "yes" if schema_valid else "NO",
        "citations": len(rec.get("policyCitations", [])),
        "tools": len(tools),
        "toolNames": tools,
        "latency": latency_ms,
    }

print(f"Framework comparison against {base}")
print("Uses five synthetic cases, the same fixtures, deterministic tools, knowledge pack and output contract.")
print("No secret values are printed. Set OPENAI_API_KEY and enable both model configurations for a live comparison.\n")
print("| Case | Framework | Schema valid | Classification | Route | Citations | Distinct tools | Latency ms |")
print("|---|---|---:|---|---|---:|---:|---:|")

results = {}
for label, fixture in fixtures:
    rows = {}
    for mode, display in modes:
        try:
            outcome = analyze(fixture, mode)
        except (urllib.error.URLError, KeyError, IndexError, TimeoutError) as exc:
            print(f"| {label} | {display} | NO | request failed: {type(exc).__name__} | - | 0 | 0 | 0 |")
            rows[mode] = None
            continue
        rows[mode] = outcome
        rec = outcome["rec"]
        print(
            f"| {label} | {display} | {outcome['schema']} | {rec['classification']} | "
            f"{rec['recommendedRoute']} | {outcome['citations']} | {outcome['tools']} | {outcome['latency']} |"
        )
    results[label] = rows

print("\nPairwise comparison (separate case records, identical intake facts):")
print("| Case | Same classification? | Same route? | Spring tools | LangChain4j tools |")
print("|---|---:|---:|---|---|")
for label, rows in results.items():
    spring = rows.get("llm")
    langchain = rows.get("langchain4j")
    if not spring or not langchain:
        print(f"| {label} | unavailable | unavailable | - | - |")
        continue
    same_classification = spring["rec"]["classification"] == langchain["rec"]["classification"]
    same_route = spring["rec"]["recommendedRoute"] == langchain["rec"]["recommendedRoute"]
    print(
        f"| {label} | {'yes' if same_classification else 'no'} | {'yes' if same_route else 'no'} | "
        f"{', '.join(spring['toolNames']) or '-'} | {', '.join(langchain['toolNames']) or '-'} |"
    )

fallbacks = []
for rows in results.values():
    for mode, outcome in rows.items():
        if outcome and (
            "model-generated analysis unavailable" in json.dumps(outcome["rec"])
            or "Automatic analysis could not complete safely" in outcome["rec"].get("rationale", "")
        ):
            fallbacks.append(mode)
if fallbacks:
    print("\nNOTE: at least one model path used its configured safe fallback. This is expected without")
    print("a live model and proves bounded failure behaviour, but it is not a model-quality comparison.")
    print("For a live comparison, configure the same provider/model/temperature for both frameworks.")
print(f"\nOPENAI_API_KEY present in this shell: {'yes' if os.environ.get('OPENAI_API_KEY') else 'no'}")
PY
