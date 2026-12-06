# Conduit: High-Level Architecture

Conduit is an LLM gateway. Client apps send chat requests to Conduit instead of to model providers. Conduit checks the request, applies limits, serves cache hits, routes to a provider, falls back on failure, streams the answer back, and records usage.

A visual version is in [architecture.html](architecture.html). Open it in any browser.

## System context

```
 CLIENTS                         CONDUIT GATEWAY (Spring Boot)                    MODEL PROVIDERS

 +---------------------+         +---------------------------------------+      +--------------------+
 | Client app (chatbot)| ------> | Data plane: POST /v1/chat/completions |      | Provider A         |
 | uses virtual key    |         |   OpenAI-compatible, streams tokens   |      | (mock or real)     |
 +---------------------+         +---------------------------------------+      +--------------------+
                                             |                                        ^
 +---------------------+                     v                                        |
 | Client app (TrustDesk)| ----> | Gateway core                          |             |
 | uses virtual key    |         |  key auth > rate limit > budget       | ------------+
 +---------------------+         |  > semantic cache > router            |
                                 |  > retry + timeout > stream relay     |      +--------------------+
 +---------------------+         |  > metering                           | ---> | Provider B         |
 | Ops console         | ------> +---------------------------------------+      | (backup, mock)     |
 | browser, admin      |         | Admin and usage API                   |      +--------------------+
 +---------------------+         |  keys, tenants, config, usage, logs   |
                                 +---------------------------------------+
 +---------------------+         | Provider adapters                     |
 | Test scripts        | ------> |  one interface, mock + real           |
 | smoke, load test    |         +---------------------------------------+
 +---------------------+                     |
                                             v
                                 +---------------------------------------+
                                 | SQLite database                       |
                                 |  keys, tenants, usage, request logs,  |
                                 |  cache entries                        |
                                 +---------------------------------------+
```

## Request lifecycle

```
Client                 Conduit gateway                     SQLite            Provider A        Provider B
  |  POST /v1/chat/completions   |                          |                   |                 |
  |  (virtual key, stream=true)  |                          |                   |                 |
  |----------------------------->|  check key, allowlist,   |                   |                 |
  |                              |  rate window, budget --->|                   |                 |
  |                              |<-------------------------|                   |                 |
  |  [rejected: distinct error]  |                          |                   |                 |
  |<-----------------------------|                          |                   |                 |
  |                              |  semantic cache lookup   |                   |                 |
  |  [hit: x-conduit-cache=hit]    |                          |                   |                 |
  |<-----------------------------|                          |                   |                 |
  |                              |  route, timeout applied  |                   |                 |
  |                              |----------------------------------------->    |                 |
  |                              |  [primary fails: retry, then fallback]      |                 |
  |                              |---------------------------------------------------------->    |
  |  tokens as they arrive       |<-----------------------------------------------------------   |
  |<-----------------------------|                          |                   |                 |
  |  data: [DONE]                |  record usage, cost, provider, fallback, latency  |          |
  |<-----------------------------|------------------------->|                   |                 |
```

## Components

| Component | Responsibility |
|---|---|
| Data plane API | OpenAI-compatible chat completions; sets `x-conduit-provider`, `x-conduit-cache`, `x-conduit-fallback`, `x-conduit-cost-usd` |
| Admin API | CRUD for virtual keys, tenants, model aliases, and fallback chains |
| Usage API | Usage by key, recent requests, cache hit rate |
| Key auth | Validates the virtual key on every request |
| Rate limiter | Per-key requests per minute, safe under concurrency |
| Budget check | Per-key monthly spend limit, updated in the same transaction as usage |
| Router | Resolves aliases such as `fast` and `smart`; `auto` picks a tier by prompt difficulty |
| Semantic cache | Matches paraphrased prompts by embedding similarity, scoped per key |
| Retry and timeout | Exponential backoff for transient errors; every upstream call has a timeout |
| Stream relay | Passes tokens through without buffering; ends with `data: [DONE]` |
| Cost metering | Computes cost from provider-reported tokens and the price table |
| Provider adapters | One interface; mock and real implementations are interchangeable |
| Ops console | Static page for usage by key, recent requests, and cache hit rate |

## Key design decisions

- **Single deployable service.** The gateway, admin API, and console run in one Spring Boot app.
- **Provider adapters behind an interface.** Mock providers satisfy the brief, so no paid keys are needed.
- **Accounting in one transactional path.** Rate limits, budget checks, and usage writes happen together, so concurrent requests cannot over-spend or over-admit.
- **Cache scoped per virtual key.** One tenant's responses are never served to another.
- **Every upstream call has a timeout.** A slow or dead provider cannot hang the gateway.

## Open questions

- Embedding source for the semantic cache: a provider API or a local model
- Difficulty classifier for `auto`: rule-based or model-based
- Real provider to integrate beyond the mocks, if any
