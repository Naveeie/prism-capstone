# Conduit Demo Runbook

This is the script for the demo video (step 16). **The video itself has not been recorded.** This file lists the six required points, the commands to run for each, and what to show on screen.

## Setup

```bash
mvn package -DskipTests
java -jar target/conduit-*.jar          # http://localhost:8080
```

Use a fresh database for a clean demo: stop the app, then `rm data/conduit.db`. The seed keys load again on the next start.

Shorthand used below:

```bash
ADMIN="Authorization: Bearer demo-admin-token"
RESEARCH="Authorization: Bearer prism-sk-research-4d5e6f"
```

Open the ops console at **http://localhost:8080/console/index.html** and paste `demo-admin-token` into the token box. Keep it open on screen throughout the demo.

## 1. Streaming response

```bash
curl -N -X POST localhost:8080/v1/chat/completions -H "$RESEARCH" -H "Content-Type: application/json" \
  -d '{"model":"fast","stream":true,"messages":[{"role":"user","content":"Explain message queues in a few sentences."}]}'
```

Show: the words arrive one at a time, about 20 ms apart, and the last line is `data: [DONE]`.

## 2. Smart routing with `auto`

```bash
curl -i -X POST localhost:8080/v1/chat/completions -H "$RESEARCH" -H "Content-Type: application/json" \
  -d '{"model":"auto","messages":[{"role":"user","content":"Prove that the square root of 2 is irrational."}]}'
curl -i -X POST localhost:8080/v1/chat/completions -H "$RESEARCH" -H "Content-Type: application/json" \
  -d '{"model":"auto","messages":[{"role":"user","content":"What is the capital of France?"}]}'
curl -s "localhost:8080/admin/logs?key=prism-sk-research-4d5e6f&limit=2" -H "$ADMIN"
```

Show: the proof goes to `alpha/alpha-large` and the trivia goes to `alpha/alpha-small`. The log's `route_reason` gives the rule that matched, for example `smart: matched "Prove"`.

## 3. Budget rejection

```bash
curl -i -X POST localhost:8080/v1/chat/completions -H "Authorization: Bearer prism-sk-budget-demo-0j1k2l" \
  -H "Content-Type: application/json" -d '{"model":"fast","messages":[{"role":"user","content":"Can I afford this?"}]}'
```

Show: 402 `budget_exceeded`, and the rejection appears in the console's recent requests as `rejected_budget`.

## 4. Rate limiting

```bash
python3 scripts/load_test.py --url http://localhost:8080 --key prism-sk-free-7g8h9i --model fast \
  --requests 30 --concurrency 10 --rpm-limit 10
```

Show: 10 accepted, 20 rate limited (429), and "Over-admission check OK".

## 5. Semantic cache hit on a paraphrased prompt

```bash
curl -i -X POST localhost:8080/v1/chat/completions -H "Authorization: Bearer prism-sk-free-7g8h9i" \
  -H "Content-Type: application/json" -d '{"model":"fast","messages":[{"role":"user","content":"What is a message queue and when should I use one?"}]}'
curl -i -X POST localhost:8080/v1/chat/completions -H "Authorization: Bearer prism-sk-free-7g8h9i" \
  -H "Content-Type: application/json" -d '{"model":"fast","messages":[{"role":"user","content":"When should I use a message queue, and what is one?"}]}'
```

Show: the second request has `x-conduit-cache: hit` and `x-conduit-cost-usd: 0`. Note: the free key's threshold is 0.85, and the mock matches shared words, so the paraphrase needs most of its words to match. If it misses, use a repeated question, which always hits.

## 6. Live provider failover

```bash
# take alpha down
curl -s -X POST localhost:8080/admin/providers/alpha/config -H "$ADMIN" -H "Content-Type: application/json" -d '{"mode":"down"}'
curl -i -X POST localhost:8080/v1/chat/completions -H "$RESEARCH" -H "Content-Type: application/json" \
  -d '{"model":"fast","messages":[{"role":"user","content":"Still answering?"}]}'
# bring alpha back
curl -s -X POST localhost:8080/admin/providers/alpha/config -H "$ADMIN" -H "Content-Type: application/json" -d '{"mode":"up"}'
curl -i -X POST localhost:8080/v1/chat/completions -H "$RESEARCH" -H "Content-Type: application/json" \
  -d '{"model":"fast","messages":[{"role":"user","content":"Back on the primary?"}]}'
```

Show: while alpha is down, `x-conduit-provider: beta/beta-small` and `x-conduit-fallback: true`. The provider health panel in the console shows alpha as `down`, then `up`. After the restore, the response comes from alpha again.

**Not in this drill:** the slow-provider and flaky-provider steps from the evaluation guide. The mock providers do not yet accept latency or failure-rate settings through the admin API.

## Then: the verification report

Show `docs/verification.md`, and run the smoke test:

```bash
python3 scripts/smoke_test.py --url http://localhost:8080 --key prism-sk-search-1a2b3c --model fast
```
