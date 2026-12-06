# Conduit: Implementation Roadmap

This roadmap lists the build steps in order. Each step is small enough to finish and test before starting the next one. Steps are grouped by what they deliver, and each one maps to a requirement in the Prism brief (`docs/briefs/prism-brief.pdf`).

## Status

| # | Step | Status |
|---|---|---|
| 0 | Project setup | Done |
| 1 | Chat request and response shape (mock endpoint) | Done |
| 2 | Provider abstraction and mock providers | Done |
| 3 | Model aliases, routing, retries, timeouts, failover | Done |
| 4 | Virtual keys and authentication | Done (keys load from seed file; errors use the contract body and codes; 401 rejections are not logged because no key is known) |
| 5 | Persistence (SQLite) | Done (keys still load from the seed file; saving them to the database comes with step 11) |
| 6 | Rate limiting | Done |
| 7 | Budgets and cost metering | Done (in memory; saved to database in step 5) |
| 8 | Streaming pass-through | Done (streaming tests run against a real server; disconnect, fallback, and [DONE] are covered) |
| 9 | Semantic cache | Done (mock embeddings; a real embedding model is still open) |
| 10 | Smart routing (`auto`) and routing eval | Done (rule-based classifier; course set 20/20, held-out set 12/14, length baseline 7/20 and 7/14; `route_reason` logged) |
| 11 | Admin and usage APIs | Done (keys, tenants, aliases stored in SQLite; admin token; usage, logs, cache stats, provider control, routing check) |
| 12 | Ops console | Done (static page at `/console/index.html`) |
| 13 | Automated tests for critical logic | Done (63 tests; includes an over-HTTP rate-limit burst and usage reconciliation) |
| 14 | Smoke, load, and eval scripts | Done (smoke and load from the course; routing eval written in Python) |
| 15 | README and verification report | Done (`README.md`, `docs/verification.md`) |
| 16 | Demo and explainer video | Runbook done (`docs/demo.md`); video not recorded |

---

## Step 0: Project setup (Done)

**Goal:** a runnable Spring Boot app.

**Built:**
- `pom.xml` with Spring Boot 3.3.5, Java 21, web and test starters
- `ConduitApplication.java`, the entry point
- `application.properties` with the app name and port
- `HealthController.java`, which serves `GET /health`

**Done when:** `curl http://localhost:8080/health` returns `{"status":"UP"}`.

---

## Step 1: Chat request and response shape (Done)

**Goal:** the OpenAI-compatible contract, with a fake answer, so clients can be built against it before real providers exist.

**Built:**
- `ChatMessage`, `ChatRequest`, and `ChatResponse` records in the `chat` package
- `ChatController`, which serves `POST /v1/chat/completions` with a mock reply and word-count token numbers
- Snake_case JSON naming, so output matches OpenAI

**Done when:** a valid request returns an OpenAI-shaped response, and an empty message list returns `400`.

**Known gap:** the response has no Conduit headers yet (`x-conduit-provider`, `x-conduit-cache`, `x-conduit-fallback`, `x-conduit-cost-usd`). They are added in steps 3, 7, and 9.

---

## Step 2: Provider abstraction and mock providers

**Goal:** the gateway talks to a provider through one interface, so mock and real providers can be swapped without changing the core code.

**Build:**
- A `ChatProvider` interface with one method to send a request and get a response
- `MockProvider` instances, configurable by name, latency, and failure rate
- A `ProviderRegistry` that finds a provider by name
- Move the fake reply logic from `ChatController` into the mock provider

**Why:** the brief requires at least two providers ("mocks count") and says the provider must sit behind an adapter.

**Done when:** the controller calls the interface, and two mock providers exist that can be turned on and off.

---

## Step 3: Model aliases, routing, retries, timeouts, failover

**Goal:** callers use simple names like `fast` and `smart`, and Conduit sends the request to the right provider, recovers from failures, and reports what happened.

**Build:**
- A gateway config file that maps aliases to a primary model and an ordered fallback chain
- A router that resolves the alias
- Timeouts on every upstream call
- Retries with exponential backoff for transient errors
- Failover to the next provider in the chain
- Response headers: `x-conduit-provider`, `x-conduit-fallback`
- Clear errors for an unknown model alias

**Why:** the brief requires automatic fallback when a provider is down, rate-limited, or degraded.

**Done when:** killing the primary mock provider causes the request to succeed on the backup, and the response shows `x-conduit-fallback: true`.

---

## Step 4: Virtual keys and authentication

**Goal:** every request must carry a valid virtual key. Keys control which models a team can use.

**Build:**
- A key model: key value, tenant, model allowlist, rate limit, monthly budget
- An `Authorization: Bearer <key>` check on the data plane
- Seed keys loaded at startup (the brief refers to `seed_keys.json`)
- One distinct error for each rejection: invalid key, model not allowed, rate limited, budget exhausted

**Why:** the brief requires per-key allowlists and a distinct error for each rejection type.

**Done when:** a request with no key, a bad key, or a disallowed model each return a different, documented error.

---

## Step 5: Persistence (SQLite)

**Goal:** keys, usage, request logs, and cache entries survive a restart.

**Build:**
- SQLite database file with tables for keys, tenants, usage records, request logs, and cache entries
- A JDBC or Spring JDBC data access layer
- Schema creation on startup

**Why:** the brief requires a reliable persistent store for these records.

**Done when:** after a restart, previously created keys and logged requests are still there.

---

## Step 6: Rate limiting

**Goal:** each key can make only a set number of requests per minute, and the limit holds even when many requests arrive at once.

**Build:**
- A sliding-window rate limiter per key
- Thread-safe counting, so concurrent requests cannot slip past the limit
- An interface, so the in-memory version can later be replaced with Redis

**Why:** the brief requires per-key requests-per-minute limits and "no over-admission" under load.

**Done when:** a burst of concurrent requests above the limit is rejected, and the count of accepted requests equals the limit.

---

## Step 7: Budgets and cost metering

**Goal:** every request has a cost in dollars, and a key stops being served once its monthly budget is used up.

**Build:**
- A price table (the brief refers to `model_pricing.json`) with price per million input and output tokens
- A cost calculator that uses the provider's reported token counts
- Monthly spend tracking per key, updated in the same transaction as the usage record
- Budget check before the request is sent
- Header: `x-conduit-cost-usd`
- Usage summary endpoint

**Why:** the brief requires metering "every request, every token, every dollar" and budget enforcement.

**Done when:** a key with a small budget is rejected after the budget is spent, and the summed usage matches the sum of the cost values.

---

## Step 8: Streaming pass-through

**Goal:** when a client sends `"stream": true`, tokens arrive as the provider produces them, not after the full answer is ready.

**Build:**
- Server-sent events (SSE) responses, one chunk per token
- Final `data: [DONE]` marker
- Usage and cost recorded when the stream ends
- Handling for a client that disconnects mid-stream

**Why:** the brief requires streaming without buffering, with usage still recorded.

**Done when:** the first tokens appear before the mock provider finishes, and the stream ends with `[DONE]`.

---

## Step 9: Semantic cache

**Goal:** if someone asks a question that means the same as an earlier one, Conduit returns the saved answer instead of calling the provider again.

**Build:**
- An embedding source (a mock embedding function first, then a real one if needed)
- Cosine similarity comparison against stored entries
- A similarity threshold
- Cache scoped per virtual key, so tenants never share answers
- Header: `x-conduit-cache: hit` or `miss`
- Hit-rate tracking

**Why:** the brief requires serving paraphrased prompts from cache and never leaking responses across tenants.

**Done when:** a reworded question gets a cache hit, and the same question from a different key gets a miss.

---

## Step 10: Smart routing (`auto`) and routing eval

**Goal:** `"model": "auto"` picks the cheap or strong model based on how hard the prompt is.

**Build:**
- A difficulty classifier (start rule-based; add a model-based one only if needed)
- A labeled eval set (the brief refers to `eval_cases.jsonl`, and the set should include short-but-hard and long-but-trivial prompts)
- A routing eval that reports accuracy per case
- A baseline that routes by prompt length only, to prove the classifier beats it

**Why:** the brief requires that smart routing beat a length-only baseline.

**Done when:** the routing eval prints accuracy for the classifier and the baseline, and the classifier scores higher.

**Notes:**
- The classifier is `routing/DifficultyClassifier`. It looks for hard-task words (prove, design, compare, debug, p95, and similar). It does not use length.
- The course cases are in `data/routing_eval.jsonl`. I read them before writing the rules, so their score is less reliable. The held-out cases are in `data/routing_heldout.jsonl`. They were written after the rules and never used to tune them.
- Known misses: a hard question with no trigger word (held_010), and a simple task that uses the phrase "step by step" (held_008).
- `request_log.route_reason` was added. An existing `data/conduit.db` must be deleted once, because `CREATE TABLE IF NOT EXISTS` does not add the column to an existing table.

---

## Step 11: Admin and usage APIs

**Goal:** create and manage keys, tenants, and aliases over HTTP, and read usage data.

**Build:**
- CRUD endpoints for virtual keys, tenants, and aliases
- Usage endpoints: usage by key, recent request logs, cache hit rate
- Simple admin authentication (a demo admin token is enough)

**Why:** the ops console and the demo both depend on these endpoints.

**Done when:** a key can be created, used, and revoked through the API alone.

---

## Step 12: Ops console

**Goal:** a simple page that shows what the gateway is doing.

**Build:**
- Static HTML and JavaScript served by Spring Boot
- Panels for usage by key, recent requests, and cache hit rate
- Reads from the usage APIs in step 11

**Why:** the brief requires a simple console showing platform activity.

**Done when:** opening the page in a browser shows live numbers after some test requests.

---

## Step 13: Automated tests for critical logic

**Goal:** the parts that must be correct are covered by tests.

**Build:**
- Unit tests: cost calculation, rate limiter, cache decisions, key allowlist checks, routing and fallback
- A concurrency test: many parallel requests against the rate limiter and budget check
- Integration test: one full request through the controller

**Why:** the brief requires automated tests for these areas.

**Done when:** `mvn test` passes and the tests cover each area above.

---

## Step 14: Smoke, load, and eval scripts

**Goal:** one command each for a quick health check, a load test, and the routing eval.

**Build:**
- `scripts/smoke_test`: sends one request through each path and checks the Conduit headers
- `scripts/load_test`: sends concurrent traffic and reports latency and accuracy of accounting
- `scripts/routing_eval`: runs the eval set from step 10

**Decision to confirm:** the brief names these as `.py` files. We can write them in Python, which is simpler for scripting, or in Java if you prefer one language throughout.

**Done when:** each script runs and prints a summary.

---

## Step 15: README and verification report

**Goal:** someone else can set up, run, and understand the project from the README alone.

**Build:**
- README with setup steps, API documentation, architecture (link to `docs/architecture.md`), routing and failover design, cache scoping, design decisions, and known limitations
- Verification report with smoke test output, load test results, routing eval accuracy, over-admission results, accounting totals, and latency summary

**Done when:** a fresh reader can run the project by following the README.

---

## Step 16: Demo and explainer video

**Goal:** a short video showing the full workflow.

**Show, in order:**
1. Streaming response
2. Smart routing with `auto`
3. Budget rejection
4. Rate limiting
5. Semantic cache hit on a paraphrased prompt
6. Live provider failover

**Done when:** the video covers all six points.

---

---

## Step 11: Admin and usage APIs (Done)

**Built:**
- Keys, tenants, and aliases in SQLite. The seed files fill them on the first start. Later starts keep the database as it is.
- `KeyStore` keeps active keys in memory. Revoked keys stay in the database, so old logs still point at a real key.
- `AliasStore` holds the aliases the router reads. Changes made through the admin API apply to the next request.
- An admin token check on `/admin/**`. The token comes from `conduit.admin-token`, or from the `CONDUIT_ADMIN_TOKEN` environment variable.
- Endpoints for keys, tenants, aliases, usage, logs, cache stats, providers, and the routing check. The full list is in the README.

**Left out:** per-user admin accounts, and provider latency or failure-rate controls.

---

## Step 12: Ops console (Done)

**Built:** `src/main/resources/static/console/index.html`. It shows cache hit rate, provider state with take-down and bring-up buttons, usage per key for this month, and the 25 most recent requests. It refreshes every 5 seconds. Table cells are filled with `textContent`, so values sent by clients are shown as plain text.

---

## Step 13: Automated tests (Done)

**Built:** 63 tests in total. New in this step: `AdminApiTest` (10 tests), `GatewayIntegrationTest` (4 tests, including a 30-request burst over HTTP and the 502 path), and a rewrite of `KeyStoreTest` to run against the database.

---

## Step 14: Scripts (Done)

**Built:** `scripts/smoke_test.py` and `scripts/load_test.py` (the course's files, unchanged), and `scripts/routing_eval.py`. The routing eval calls `POST /admin/routing/classify`, which runs the same classifier as `auto` and calls no provider.

**Decision made:** Python, because the brief names `.py` files.

---

## Step 15: Documentation (Done)

**Built:** `README.md` (setup, endpoints, errors, how each part works, limitations) and `docs/verification.md` (numbers from real runs, with the known gaps).

---

## Step 16: Demo (Runbook done, video not recorded)

**Built:** `docs/demo.md`, which covers the six points in order, with the command and the expected result for each.

**Not done:** recording the video.

---

## Open items

- **Provided data files:** the brief refers to `model_pricing.json`, `seed_keys.json`, `gateway_config.sample.json`, and `eval_cases.jsonl`. These are not in the project folder yet. We need to either obtain them from the course or create our own versions that follow the same structure.
- **Semantic cache embeddings:** still open. The cache uses mock embeddings (see the verification report, section 8).
- **Script language:** decided as Python (step 14).
- **Real provider:** still open. Only the mock providers are in use.
- **Stream headers:** `x-conduit-provider` and `x-conduit-fallback` are not sent on streams (see the README).
- **Budget demo key:** rejects the first request, where the contract expects one to pass.
- **Local database:** an existing `data/conduit.db` from before step 10 has no `route_reason` column. Delete it once to start fresh.

## Assessment criteria (from the Prism brief)

The brief does not give percentage weights. It asks these questions:

- **Functionality:** Does the gateway load the data, serve OpenAI-compatible completions over two providers, stream correctly, enforce keys, rate limits, and budgets, fail over, route `auto` traffic, cache semantically, meter usage, and show activity in the console?
- **Correctness under pressure:** Is usage accurate under concurrent requests? Is there no over-admission? Does failover work when a provider is down? Does the cache avoid leaking responses across tenants?
- **Code quality:** Is the code clean, organized, and easy to follow?
- **Design and structure:** Does the design show understanding of streaming, provider adapters, rate limiting, cost metering, retries, failover, and multi-tenancy?
- **Documentation and demo:** Is the README clear, and does the demo show the full workflow?

Steps 1 through 14 cover the functionality and correctness criteria. Step 15 covers documentation, and step 16 covers the demo.
