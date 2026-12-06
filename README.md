# Conduit

Conduit is an LLM gateway. Client applications send chat requests to Conduit with a virtual key, and Conduit decides which model answers, enforces each team's limits and budget, caches answers, and records what happened. It is a Spring Boot 3.3 app on Java 21, with SQLite for storage and mock providers, so it runs with no paid API keys.

- Architecture overview: [docs/architecture.md](docs/architecture.md) (open [docs/architecture.html](docs/architecture.html) for the diagram)
- Build plan: [docs/roadmap.md](docs/roadmap.md)
- Verification results: [docs/verification.md](docs/verification.md)
- Demo script: [docs/demo.md](docs/demo.md)

## Requirements

- Java 21
- Maven 3.9 or later

## Run it

```bash
mvn package -DskipTests
java -jar target/conduit-*.jar
```

The app listens on port 8080. On the first start it creates `data/conduit.db` and loads the four seed keys from `data/seed_keys.json`. Later starts keep the database as it is.

The admin token defaults to `demo-admin-token`. To use another value, set `CONDUIT_ADMIN_TOKEN` before starting.

Try it:

```bash
curl -X POST localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer prism-sk-research-4d5e6f" -H "Content-Type: application/json" \
  -d '{"model":"auto","messages":[{"role":"user","content":"Prove that the square root of 2 is irrational."}]}'
```

The ops console is at http://localhost:8080/console/index.html. Paste the admin token into the box.

## Seed keys

| Team | Key | Budget (USD/month) | Requests/min | Models | Cache |
|---|---|---|---|---|---|
| search | `prism-sk-search-1a2b3c` | 50 | 60 | fast | on, threshold 0.92 |
| research | `prism-sk-research-4d5e6f` | 500 | 300 | fast, smart, auto | off |
| free-tier | `prism-sk-free-7g8h9i` | 5 | 10 | fast | on, threshold 0.85 |
| budget-demo | `prism-sk-budget-demo-0j1k2l` | 0.00001 | 60 | fast | off |

## Endpoints

### Data plane (virtual key in `Authorization: Bearer <key>`)

| Method and path | What it does |
|---|---|
| `POST /v1/chat/completions` | OpenAI-compatible chat. Set `"stream": true` for server-sent events, which end with `data: [DONE]`. |
| `GET /health` | `{"status":"UP"}` |

Response headers on a normal answer: `x-conduit-provider`, `x-conduit-cache` (`hit` or `miss`), `x-conduit-fallback` (`true` or `false`), and `x-conduit-cost-usd`. On a streamed answer, only `x-conduit-cache` is sent before the body (see Known limitations).

### Admin plane (`Authorization: Bearer <admin token>`)

| Method and path | What it does |
|---|---|
| `GET /admin/keys` | List every key, including revoked ones |
| `POST /admin/keys` | Create a key. Body: `team`, `monthly_budget_usd`, `rate_limit.requests_per_minute`, `model_allowlist`, `semantic_cache` (optional) |
| `DELETE /admin/keys/{key}` | Revoke a key. Its request logs stay. |
| `GET /admin/tenants`, `POST /admin/tenants` | List or create tenants (`{"name": ...}`). A key must belong to a tenant. |
| `DELETE /admin/tenants/{name}` | Delete a tenant. Refused while keys still point at it. |
| `GET /admin/aliases` | List model aliases and their targets |
| `PUT /admin/aliases/{alias}` | Create or replace an alias. Body: `{"targets": ["alpha/alpha-small", "beta/beta-small"]}`. Takes effect on the next request. |
| `DELETE /admin/aliases/{alias}` | Delete an alias |
| `GET /admin/usage?key=...&from=YYYY-MM-DD&to=YYYY-MM-DD` | Requests, tokens, cost, and cache hits for one key. Defaults to this month. |
| `GET /admin/logs?key=...&limit=50` | Recent request log rows, newest first. `key` is optional. |
| `GET /admin/cache/stats?key=...` | Cache hits, misses, and hit rate. `key` is optional. |
| `GET /admin/providers/health` | Each provider's mode (`up` or `down`) |
| `POST /admin/providers/{name}/config` | Body `{"mode": "up"}` or `{"mode": "down"}`. Only the mock providers can be switched. |
| `POST /admin/routing/classify` | Body `{"prompt": ...}`. Returns the tier `auto` would pick and the reason. No provider is called. |

### Errors

Every rejection returns the same body shape:

```json
{"error": {"message": "...", "type": "budget_exceeded", "code": "budget_exceeded"}}
```

| Case | Status | `type` |
|---|---|---|
| Missing or unknown key (data plane), or missing admin token | 401 | `authentication_error` |
| Model not on the key's allowlist | 403 | `model_not_allowed` |
| Rate limit exceeded | 429 | `rate_limit_exceeded` |
| Monthly budget exhausted | 402 | `budget_exceeded` |
| Unknown model or alias | 404 | `not_found_error` |
| Bad request body, bad admin input | 400 | `invalid_request_error` |
| Tenant or alias conflict | 409 | `conflict_error` |
| Every provider failed | 502 | `upstream_error` |

## How it works

**Request order.** For every chat request: authenticate the key, check the allowlist, check the rate limit, validate the body, resolve the model (`auto` is classified here), route to providers, check the semantic cache, reserve the worst-case cost against the budget, call the provider with failover, settle the real cost, and write a log row. Each refusal returns before any money is spent or any provider is called. Every refusal after authentication writes its own log row. A 401 is not logged, because there is no key to log it against.

**Routing (`auto`).** `routing/DifficultyClassifier` looks for words that usually mean a task needs careful reasoning, such as *prove*, *design*, *compare*, *debug*, *p99*, or *migration*. A match picks `smart`. No match picks `fast`. Prompt length is not used, because the eval set includes long prompts with trivial tasks. The reason is stored in `request_log.route_reason`. Measured accuracy and the length-only comparison are in [docs/verification.md](docs/verification.md).

**Failover.** Each alias is an ordered list of provider/model targets. Each target gets a timeout (2 s by default) and retries with doubling backoff. If a target fails, the next one is tried, but only before the first piece of a stream has reached the client. Once any piece has been sent, Conduit never switches provider mid-answer.

**Cancellation.** A streaming client that disconnects stops the provider call. The request is logged as `client_disconnected`, and the cost of the words already sent is charged.

**Budgets.** A request reserves its worst-case cost (the full prompt plus `max_tokens`, at the highest price in its chain) before the provider is called. When the call ends, the reservation is replaced with the real cost. A failed call releases the reservation. Each key's steps run under that key's lock, so two requests cannot both spend the last dollars.

**Rate limits.** A token bucket per key, held in memory and guarded by a lock per bucket. No request can pass the limit, even under a burst.

**Semantic cache.** Answers are stored per virtual key and per model name, so one team never receives another team's answer. A question is a hit when its similarity to a saved question is at or above that key's threshold. Embeddings come from a mock that counts shared words, so paraphrases need to share vocabulary. A real embedding model would improve this.

**Storage.** SQLite holds keys, tenants, aliases, usage, request logs, and cache entries. Money is stored as text and summed with `BigDecimal`, so values are exact. Keys and aliases are loaded into memory at startup, and the admin API keeps memory and the database in step.

## Scripts

Scripts are in `scripts/` and need only Python 3.9 or later.

```bash
# Contract checks: headers, streaming, auth, errors, cache hit and miss
python3 scripts/smoke_test.py --url http://localhost:8080 --key prism-sk-search-1a2b3c --model fast

# Concurrency: over-admission against the limit, and client-side totals to compare with /admin/usage
python3 scripts/load_test.py --url http://localhost:8080 --key prism-sk-free-7g8h9i --model fast \
  --requests 30 --concurrency 10 --rpm-limit 10

# Routing eval: accuracy of the classifier on the labelled cases, with the reason for each
python3 scripts/routing_eval.py --url http://localhost:8080 --admin-token demo-admin-token \
  --file data/routing_eval.jsonl --file data/routing_heldout.jsonl
```

## Tests

```bash
mvn test
```

63 tests cover the cost arithmetic, rate limiting, budgets, the cache, the allowlist, routing and failover, streaming, the admin API, and a concurrent burst over HTTP. Integration tests run the real server on a random port with a temporary database, so `data/conduit.db` is never touched.

## Known limitations

- **Streaming headers.** `x-conduit-provider` and `x-conduit-fallback` are not sent on streamed responses, because the provider is not known before the first piece. The contract asks for them before the body.
- **Budget demo key.** It rejects the first request. The course contract expects one request to succeed before the rejection. Its budget is below the worst-case cost of any request, so the reservation fails at once.
- **Mock providers.** They ignore `max_tokens`, so the budget's worst-case estimate is not tested against a real provider's behaviour.
- **Single instance.** Rate-limit buckets and budget holds live in memory, so limits are correct for one process only.
- **Health.** Provider health is the mode you set, not a measure from traffic. The slow-provider and flaky-provider drill controls are not built.
- **Cache matching.** Mock embeddings match shared words, so paraphrases with different vocabulary miss.
- **Classifier.** Keyword rules miss hard questions that use no trigger word, and they flag some simple ones (see [docs/verification.md](docs/verification.md), section 3).
- **401 logging.** Requests with a missing or unknown key are not logged, because there is no key to log them against.
- **Admin auth.** One shared token. There are no user accounts.

## Project layout

```
src/main/java/com/airtribe/conduit/
  admin/       admin API controllers and the token check
  auth/        virtual keys (key store)
  budget/      price table and budget ledger
  cache/       embeddings and the semantic cache
  chat/        the chat endpoint, request and response shapes, streaming
  error/       the error body and error handler
  provider/    provider interface, mock providers, router, failover
  ratelimit/   token bucket per key
  routing/     the auto classifier and the alias store
  store/       SQLite repositories (SQL lives only here)
src/main/resources/
  schema.sql, application.properties
  static/console/index.html    ops console
data/          seed keys, prices, gateway config sample, routing eval sets
scripts/       smoke, load, and routing eval scripts
docs/          architecture, roadmap, verification report, demo runbook
```
