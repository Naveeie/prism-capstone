# Conduit Verification Report

Every number here comes from a run on the code in this folder, on 4 December 2026, on a Mac, with the gateway started as `java -jar target/conduit-*.jar` on a temporary database. Nothing was copied from the course.

## 1. Unit and integration tests (`mvn test`)

**63 tests, 0 failures, 0 errors. BUILD SUCCESS.**

| Test class | Tests | What it covers |
|---|---|---|
| `GatewayIntegrationTest` | 4 | allowlist refusal logged, rate-limit burst over HTTP, 502 when every provider is down, budget rejection logged |
| `AdminApiTest` | 10 | admin token, key create and revoke, unknown tenant or model, alias change without restart, unknown provider, tenant rules, usage reconciliation, route reason in logs, cache stats, provider take-down and fallback |
| `KeyStoreTest` | 8 | seed loading, restart does not reseed, created key survives a restart, revoked key refused, bad seed file refused |
| `ChatStreamingTest` | 4 | SSE format and `[DONE]`, first piece before the provider finishes, client leaving settles the cost, fallback before the first piece |
| `FailoverServiceTest` | 9 | primary, fallback, timeout, retries, stream rules |
| `MockProviderStreamTest` | 5 | streaming chunks, interrupt, failure |
| `InMemoryRateLimiterTest` | 5 | bucket limits, refill, concurrent load never admits more than the limit |
| `BudgetLedgerTest` | 8 | reserve, settle, release, restart, concurrent budget never overspent |
| `PriceTableTest` | 3 | cost arithmetic |
| `SemanticCacheTest` | 5 | reworded hit, cross-key miss, threshold, cache off |
| `RoutingEvalTest` | 2 | classifier beats the length baseline on both labelled sets (see section 3) |

## 2. Course smoke test (`scripts/smoke_test.py`)

Run with the search key, which is allowed `fast`:

```
python3 scripts/smoke_test.py --url http://localhost:9401 --key prism-sk-search-1a2b3c --model fast
```

**Result: 17 passed, 1 warning, 0 failed. Exit code 0.**

- Every header check passed: `x-conduit-provider`, `x-conduit-cache`, `x-conduit-cost-usd`.
- Streaming: `text/event-stream`, 10 data lines, ends with `data: [DONE]`.
- Invalid key: 401. Cache repeat: hit. Unrelated prompt: miss.
- **WARN, paraphrase pair B** (`req_cache_b1` / `req_cache_b2` style): miss. Pair A was a hit.
  - The search key's threshold is 0.92. The mock embedding counts shared words, so a paraphrase that reorders the question and changes its wording falls below 0.92. A real embedding model would likely score it higher.
- Unknown model `no-such-model-xyz` returned **403 `model_not_allowed`**, not 404. The search key's allowlist refuses the name before routing runs. The contract allows this, and the body is a clear 4xx error.

Not run: the near-miss case `req_cache_a3`. The sample requests file was not used in this run.

## 3. Routing eval (`scripts/routing_eval.py`)

The script calls `POST /admin/routing/classify`, which runs the same classifier that `auto` uses and calls no provider. The `expected_tier` field is never sent to the classifier.

| Set | Classifier | Length-only baseline (over 30 words is smart) |
|---|---|---|
| Course cases `data/routing_eval.jsonl` (20) | **20/20 (100%)** | 7/20 (35%) |
| Held-out cases `data/routing_heldout.jsonl` (14) | **12/14 (86%)** | 7/14 (50%) |
| Both files together (34) | **32/34 (94.1%)** | — |

Full per-case results with the reason for each choice are in `docs/routing_eval_results.json`.

**Read these numbers carefully.** I wrote the rules after reading the 20 course cases, so their 100% is not a fair test. The 14 held-out cases were written after the rules and were not used to tune them. The honest estimate is the held-out score, 86%.

**The two misses:**
- **held_008** ("Show the steps to solve 3x + 7 = 22, step by step."): labelled `fast`, classified `smart`, because the rule for "step by step" fires. A simple equation should be `fast`. The rule is too broad.
- **held_010** (two services overwriting the same row, asking for the cause and a fix): labelled `smart`, classified `fast`. It describes a hard concurrency bug without using any trigger word. A keyword rule cannot see this. A model-based classifier could.

The method is a list of hard-task words in `routing/DifficultyClassifier`. It ignores length, because the traps show that length misleads. The method beats the length baseline on both sets.

## 4. Load test (`scripts/load_test.py`)

Run against the free-tier key, which allows 10 requests per minute, on the mock providers:

```
python3 scripts/load_test.py --url http://localhost:9401 --key prism-sk-free-7g8h9i --model fast --requests 30 --concurrency 10 --rpm-limit 10
```

| Measure | Result |
|---|---|
| Burst time | 0.1 s |
| Accepted (200) | 10 |
| Rate limited (429) | 20 |
| **Over-admission** | **none: 10 accepted, limit 10** |
| Latency avg / p95 (accepted) | 93 ms / 108 ms |

Latency is a sanity number. It includes 10 threads sharing one machine and the mock's 50 ms delay.

## 5. Accounting reconciliation

The load test's client-side totals, compared with `GET /admin/usage?key=prism-sk-free-7g8h9i` for the same window:

| Measure | Client (load test) | Usage API |
|---|---|---|
| Requests | 10 | 10 |
| Prompt tokens | 120 | 120 |
| Completion tokens | 170 | 170 |
| Cost (USD) | 0.000120 (sum of `x-conduit-cost-usd`) | 0.000120 |

**Exact match.** The usage API counts `ok` and `cache_hit` rows for requests, and sums their tokens. It sums cost across every charged row, including streams that were cut short.

## 6. Live contract checks

| Check | Result |
|---|---|
| Admin route without a token | 401 `authentication_error` |
| Both providers down | 502 `upstream_error`, logged as `upstream_error` |
| Alpha down, beta up | 200, `x-conduit-provider: beta/beta-small`, `x-conduit-fallback: true` |
| Budget demo key | 402 `budget_exceeded`, logged as `rejected_budget` |
| Streaming (research key) | 10 data events, ends with `data: [DONE]` |
| Key created through the admin API, after a restart | still accepted, 200 |
| Console page `/console/index.html` | 200, `text/html` |
| Cache stats across the run | 2 hits, 29 misses (6.5% hit rate) |

## 7. Gateway overhead

Method: ten non-streaming requests with unique prompts (so none are cache hits) on the research key, timed with `curl -w %{time_total}`. The `fast` alias goes to alpha, which waits 50 ms before answering.

- Median total: 65 ms. Minimum 61 ms, maximum 67 ms.
- Gateway overhead, roughly: 65 ms minus the 50 ms mock delay, so about **15 ms** at the median. This includes curl and the local network stack.

This is coarse. A proper measurement would compare against a direct call to the mock.

## 8. Known gaps

- **Streaming headers.** The contract requires `x-conduit-provider` and `x-conduit-fallback` on streamed responses, sent before the body. Conduit does not send them yet, because the chosen provider is not known until the first piece. Only `x-conduit-cache` is sent.
- **Budget demo key.** The contract expects it to let one request through and then reject. Conduit reserves the worst-case cost first, which is above $0.00001 for any request, so it rejects the first request. The 402 is correct and logged, but the "one request through" step is not met.
- **401 logging.** Requests with a missing or unknown key are not logged, because there is no key to log them against.
- **Log fields not stored.** `retries` and `cache` as separate fields are not stored. A cache hit is recorded as `status: cache_hit`.
- **Provider health** is the set mode (`up` or `down`). It is not measured from traffic, and there are no slow or flaky drill controls (`latency_ms`, `fail_rate`).
- **Rate limits and budgets are in memory** for rate limits and holds. This is correct for one instance only.
- **Budget overshoot.** Each request reserves its worst case. Overshoot is possible only if a provider returns more tokens than `max_tokens` allows. The mock providers ignore `max_tokens`.
- **Semantic cache** uses mock embeddings based on shared words. Paraphrase behaviour depends on wording (see section 2).
- **Admin auth** is one shared demo token. There are no per-user accounts.
- **The request log has no index** on `(virtual_key, created_at)`. Usage queries scan the rows for one key, which is fine at demo volume.
