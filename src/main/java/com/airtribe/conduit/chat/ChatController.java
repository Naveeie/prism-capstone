package com.airtribe.conduit.chat;

import com.airtribe.conduit.auth.AuthService;
import com.airtribe.conduit.auth.VirtualKey;
import com.airtribe.conduit.error.GatewayException;
import com.airtribe.conduit.budget.BudgetLedger;
import com.airtribe.conduit.budget.PriceTable;
import com.airtribe.conduit.cache.SemanticCache;
import com.airtribe.conduit.provider.FailoverService;
import com.airtribe.conduit.provider.ModelRouter;
import com.airtribe.conduit.provider.ProviderException;
import com.airtribe.conduit.ratelimit.RateLimiter;
import com.airtribe.conduit.routing.DifficultyClassifier;
import com.airtribe.conduit.store.RequestLogRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

// Handles POST /v1/chat/completions, the endpoint client apps call.
// Steps, in order:
//   1. authenticate the key and check the model allowlist
//   2. check the rate limit
//   3. validate the body, pick fast or smart when the model is "auto", and route to providers
//   4. reserve the worst-case cost against the monthly budget
//   5. call the providers with failover (a normal answer, or a stream)
//   6. settle the reservation with the real cost, save a log row, and report the result
@RestController
public class ChatController {

    // The model name that asks Conduit to pick fast or smart for each request.
    private static final String AUTO = "auto";

    private final AuthService auth;
    private final RateLimiter rateLimiter;
    private final ModelRouter router;
    private final FailoverService failover;
    private final BudgetLedger budget;
    private final PriceTable prices;
    private final RequestLogRepository requestLog;
    private final ObjectMapper json;
    private final SemanticCache semanticCache;
    private final DifficultyClassifier classifier;
    private final int defaultMaxOutputTokens;

    // Spring passes in the shared services automatically (dependency injection).
    public ChatController(
            AuthService auth,
            RateLimiter rateLimiter,
            ModelRouter router,
            FailoverService failover,
            BudgetLedger budget,
            PriceTable prices,
            RequestLogRepository requestLog,
            ObjectMapper json,
            SemanticCache semanticCache,
            DifficultyClassifier classifier,
            @Value("${conduit.default-max-output-tokens}") int defaultMaxOutputTokens) {
        this.auth = auth;
        this.rateLimiter = rateLimiter;
        this.router = router;
        this.failover = failover;
        this.budget = budget;
        this.prices = prices;
        this.requestLog = requestLog;
        this.json = json;
        this.semanticCache = semanticCache;
        this.classifier = classifier;
        this.defaultMaxOutputTokens = defaultMaxOutputTokens;
    }

    // Returns a ChatResponse for normal requests. For "stream": true, it writes the answer as it arrives
    // and returns null, because the response has already been written.
    @PostMapping("/v1/chat/completions")
    public ResponseEntity<ChatResponse> complete(
            // required = false lets the request reach our code even without the header,
            // so AuthService can return a clear 401 instead of Spring's generic error.
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody ChatRequest request,
            HttpServletResponse servletResponse) throws IOException {

        long startNanos = System.nanoTime();

        // 1. Who is calling, and are they allowed to use this model?
        VirtualKey key = auth.authenticate(authorization);

        // Is this key allowed to use the requested model? A refusal is logged against the key.
        if (!key.allows(request.model())) {
            logRejection(key, request, "rejected_allowlist", null, startNanos);
            throw new GatewayException(HttpStatus.FORBIDDEN, "model_not_allowed",
                    "Model '" + request.model() + "' is not allowed for this API key");
        }

        // 2. Is this key sending too fast? Refused requests never reach a provider, so they cost nothing.
        if (!rateLimiter.tryAcquire(key.virtualKey(), key.rateLimit().requestsPerMinute())) {
            logRejection(key, request, "rejected_rate_limit", null, startNanos);
            throw new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "rate_limit_exceeded",
                    "Rate limit exceeded for this API key");
        }

        // 3. The request must be complete, and the model must be configured.
        if (request.model() == null || request.model().isBlank()) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", "model must not be empty");
        }
        if (request.messages() == null || request.messages().isEmpty()) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", "messages must not be empty");
        }
        // "auto" is not a configured alias. The classifier turns it into "fast" or "smart" first,
        // and the reason is saved in the log so the choice can be explained later.
        String alias = request.model();
        String routeReason = null;
        if (AUTO.equals(alias)) {
            DifficultyClassifier.Decision decision = classifier.classify(
                    request.messages().get(request.messages().size() - 1).content());
            alias = decision.tier();
            routeReason = decision.reason();
        }
        List<ModelRouter.Target> chain;
        try {
            chain = router.route(alias);
        } catch (IllegalArgumentException e) {
            throw new GatewayException(HttpStatus.NOT_FOUND, "not_found_error", e.getMessage());
        }

        // 3b. Semantic cache: a similar earlier question from this key gets its saved answer, at no cost.
        // This runs before the budget hold, so a cache hit never needs budget room.
        Optional<SemanticCache.Hit> cached = semanticCache.find(key, request);
        if (cached.isPresent()) {
            return replayFromCache(servletResponse, key, request, cached.get(), startNanos, routeReason);
        }

        // 4. Hold the worst-case cost. If it does not fit in the remaining budget, refuse now.
        BigDecimal estimate = worstCaseCost(chain, request);
        Optional<BudgetLedger.Reservation> reservation =
                budget.reserve(key.virtualKey(), key.monthlyBudgetUsd(), estimate);
        if (reservation.isEmpty()) {
            logRejection(key, request, "rejected_budget", routeReason, startNanos);
            throw new GatewayException(HttpStatus.PAYMENT_REQUIRED, "budget_exceeded",
                    "Monthly budget exhausted for this API key");
        }

        // A streamed request writes its own response, and settles the reservation when the stream ends.
        if (request.stream()) {
            streamAnswer(servletResponse, key, request, chain, reservation.get(), startNanos, routeReason);
            return null;
        }

        // 5 and 6. Call the providers. If anything fails, give the held money back.
        FailoverService.Result result;
        BigDecimal cost;
        try {
            result = failover.complete(chain, request);
            ChatResponse.Usage usage = result.response().usage();
            cost = prices.cost(result.target().model(), usage.promptTokens(), usage.completionTokens());
        } catch (ProviderException e) {
            budget.release(reservation.get());
            logRejection(key, request, "upstream_error", routeReason, startNanos);
            throw new GatewayException(HttpStatus.BAD_GATEWAY, "upstream_error", e.getMessage());
        } catch (RuntimeException e) {
            budget.release(reservation.get());
            throw e;
        }

        ChatResponse.Usage usage = result.response().usage();

        // Replace the hold with the real cost, so unused budget becomes available again.
        budget.settle(reservation.get(), cost, usage.promptTokens(), usage.completionTokens());

        requestLog.insert(new RequestLogRepository.Entry(
                key.virtualKey(),
                request.model(),
                result.target().label(),
                "ok",
                usage.promptTokens(),
                usage.completionTokens(),
                cost,
                result.fallbackUsed(),
                elapsedMillis(startNanos),
                routeReason,
                Instant.now()));

        // Save the answer so a similar question from this key can reuse it later.
        semanticCache.store(key, request, answerText(result.response()), usage.promptTokens(), usage.completionTokens());

        // Headers tell the client which provider answered, whether it came from cache, whether a fallback
        // was needed, and what it cost.
        return ResponseEntity.ok()
                .header("x-conduit-provider", result.target().label())
                .header("x-conduit-cache", "miss")
                .header("x-conduit-fallback", String.valueOf(result.fallbackUsed()))
                .header("x-conduit-cost-usd", cost.toPlainString())
                .body(result.response());
    }

    // Answers from a saved answer. No provider is called, so the cost is zero and no budget is held.
    // A streamed request gets the saved text as pieces, so clients see the same format either way.
    private ResponseEntity<ChatResponse> replayFromCache(HttpServletResponse servletResponse, VirtualKey key,
                                                         ChatRequest request, SemanticCache.Hit hit,
                                                         long startNanos, String routeReason) throws IOException {
        requestLog.insert(new RequestLogRepository.Entry(
                key.virtualKey(), request.model(), null, "cache_hit",
                hit.promptTokens(), hit.completionTokens(), BigDecimal.ZERO, null,
                elapsedMillis(startNanos), routeReason, Instant.now()));

        if (request.stream()) {
            servletResponse.setContentType("text/event-stream");
            servletResponse.setHeader("Cache-Control", "no-cache");
            servletResponse.setHeader("x-conduit-provider", "cache");
            servletResponse.setHeader("x-conduit-cache", "hit");
            servletResponse.setHeader("x-conduit-fallback", "false");
            OutputStream out = servletResponse.getOutputStream();
            String chatId = "chatcmpl-conduit-cache-" + System.nanoTime();
            AtomicBoolean cancelled = new AtomicBoolean(false);
            try {
                for (String piece : hit.response().split("(?<=\\s)")) {
                    writeEvent(out, toJson(ChatChunk.piece(chatId, request.model(), piece)), cancelled);
                }
                finishEvents(out, "[DONE]", cancelled);
            } catch (UncheckedIOException e) {
                // The client left part way through. Nothing is charged for a cache hit either way.
            }
            return null;
        }

        ChatResponse response = new ChatResponse(
                "chatcmpl-conduit-cache-" + System.nanoTime(),
                "chat.completion",
                System.currentTimeMillis() / 1000,
                request.model(),
                List.of(new ChatResponse.Choice(0, new ChatMessage("assistant", hit.response()), "stop")),
                new ChatResponse.Usage(hit.promptTokens(), hit.completionTokens(),
                        hit.promptTokens() + hit.completionTokens()));

        return ResponseEntity.ok()
                .header("x-conduit-provider", "cache")
                .header("x-conduit-cache", "hit")
                .header("x-conduit-fallback", "false")
                .header("x-conduit-cost-usd", "0")
                .body(response);
    }

    private static String answerText(ChatResponse response) {
        return response.choices().get(0).message().content();
    }

    // Writes the answer as server-sent events: one event per piece, then "data: [DONE]".
    // Any failed write means the client has left. That sets cancelled, which stops the provider.
    // The stream always ends by settling the reservation exactly once, whatever happened.
    private void streamAnswer(HttpServletResponse servletResponse, VirtualKey key, ChatRequest request,
                              List<ModelRouter.Target> chain, BudgetLedger.Reservation reservation,
                              long startNanos, String routeReason) throws IOException {
        servletResponse.setContentType("text/event-stream");
        servletResponse.setHeader("Cache-Control", "no-cache");
        // The cache missed, which is known before the first piece.
        servletResponse.setHeader("x-conduit-cache", "miss");
        OutputStream out = servletResponse.getOutputStream();

        AtomicBoolean cancelled = new AtomicBoolean(false);
        StringBuilder received = new StringBuilder();
        String chatId = "chatcmpl-conduit-" + System.nanoTime();

        try {
            FailoverService.StreamResult result = failover.stream(chain, request, piece -> {
                received.append(piece);
                writeEvent(out, toJson(ChatChunk.piece(chatId, request.model(), piece)), cancelled);
            }, cancelled);

            ChatResponse.Usage usage = result.usage();
            BigDecimal cost = prices.cost(result.target().model(), usage.promptTokens(), usage.completionTokens());
            budget.settle(reservation, cost, usage.promptTokens(), usage.completionTokens());
            requestLog.insert(new RequestLogRepository.Entry(
                    key.virtualKey(), request.model(), result.target().label(), "ok",
                    usage.promptTokens(), usage.completionTokens(), cost, result.fallbackUsed(),
                    elapsedMillis(startNanos), routeReason, Instant.now()));

            semanticCache.store(key, request, received.toString(), usage.promptTokens(), usage.completionTokens());

            finishEvents(out, "[DONE]", cancelled);
        } catch (ProviderException e) {
            boolean clientLeft = cancelled.get();
            if (received.isEmpty() && !clientLeft) {
                // Nothing reached the client and the provider failed, so nothing is owed. Give the hold back.
                budget.release(reservation);
                logRejection(key, request, "upstream_error", routeReason, startNanos);
                finishEvents(out, errorJson(e.getMessage()), cancelled);
                return;
            }

            // Charge for what was produced: the full prompt, plus the words that were actually sent.
            // Prompt and completion are counted as words, as the mock does. Real providers report exact counts.
            // Fallback happens only before the first piece, so when pieces were sent, the first target answered.
            // Known gap: if a fallback happened before the first piece, this price is only an estimate.
            int promptTokens = request.estimatedPromptTokens();
            int completionTokens = countWords(received.toString());
            BigDecimal cost = prices.cost(chain.get(0).model(), promptTokens, completionTokens);
            budget.settle(reservation, cost, promptTokens, completionTokens);
            String status = clientLeft ? "client_disconnected" : "upstream_error";
            requestLog.insert(new RequestLogRepository.Entry(
                    key.virtualKey(), request.model(), null, status,
                    promptTokens, completionTokens, cost, null,
                    elapsedMillis(startNanos), routeReason, Instant.now()));

            if (!clientLeft) {
                finishEvents(out, errorJson(e.getMessage()), cancelled);
            }
        }
    }

    // Writes one server-sent event. A failed write means the client is gone, so it sets cancelled.
    private static void writeEvent(OutputStream out, String payload, AtomicBoolean cancelled) {
        try {
            out.write(("data: " + payload + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            cancelled.set(true);
            throw new UncheckedIOException(e);
        }
    }

    // Writes the last event. If the client has already left, there is nobody to tell.
    private static void finishEvents(OutputStream out, String payload, AtomicBoolean cancelled) {
        try {
            writeEvent(out, payload, cancelled);
        } catch (UncheckedIOException ignored) {
            // The client left, so there is nobody to tell.
        }
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write JSON", e);
        }
    }

    private String errorJson(String message) {
        return toJson(Map.of("error", Map.of("message", message, "type", "upstream_error")));
    }

    // Records a request that was refused or failed before a provider answered.
    private void logRejection(VirtualKey key, ChatRequest request, String status, String routeReason,
                              long startNanos) {
        requestLog.insert(new RequestLogRepository.Entry(
                key.virtualKey(),
                request.model(),
                null,
                status,
                null,
                null,
                null,
                null,
                elapsedMillis(startNanos),
                routeReason,
                Instant.now()));
    }

    private static long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    // Same counting rule as the mock provider: one word is one token.
    private static int countWords(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return text.trim().split("\\s+").length;
    }

    // The most this request could cost: the full prompt, plus the longest answer it allows.
    // Targets may have different prices, so the highest price in the chain is used.
    private BigDecimal worstCaseCost(List<ModelRouter.Target> chain, ChatRequest request) {
        int maxOutput = request.maxTokens() != null ? request.maxTokens() : defaultMaxOutputTokens;
        int promptTokens = request.estimatedPromptTokens();
        return chain.stream()
                .map(target -> prices.cost(target.model(), promptTokens, maxOutput))
                .max(BigDecimal::compareTo)
                .orElseThrow();
    }
}
