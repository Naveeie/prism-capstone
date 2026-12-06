package com.airtribe.conduit.admin;

import com.airtribe.conduit.error.GatewayException;
import com.airtribe.conduit.routing.DifficultyClassifier;
import com.airtribe.conduit.store.RequestLogRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Admin API for usage: spend and tokens per key, request logs, cache hit rate, and a routing check.
// Everything here reads the request log, so the numbers match what the data plane recorded.
@RestController
@RequestMapping("/admin")
public class UsageAdminController {

    // Totals for one key over a date range. Both dates are inclusive, in UTC.
    // requests and tokens count what the client received (ok and cache_hit).
    // cost_usd also includes charges for streams that were cut short, which the client never saw in full.
    public record UsageSummary(
            String key,
            LocalDate from,
            LocalDate to,
            long requests,
            long promptTokens,
            long completionTokens,
            BigDecimal costUsd,
            long cacheHits) {
    }

    public record CacheStats(String key, long hits, long misses, double hitRate) {
    }

    public record ClassifyRequest(String prompt) {
    }

    private static final int MAX_LOG_LIMIT = 500;

    private final RequestLogRepository logs;
    private final DifficultyClassifier classifier;

    public UsageAdminController(RequestLogRepository logs, DifficultyClassifier classifier) {
        this.logs = logs;
        this.classifier = classifier;
    }

    @GetMapping("/usage")
    public UsageSummary usage(
            @RequestParam(required = false) String key,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        requireKey(key);
        LocalDate start = from != null ? from : YearMonth.now(ZoneOffset.UTC).atDay(1);
        LocalDate end = to != null ? to : LocalDate.now(ZoneOffset.UTC);

        List<RequestLogRepository.Row> rows = logs.between(key,
                start.atStartOfDay().toInstant(ZoneOffset.UTC),
                end.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));

        long requests = 0;
        long promptTokens = 0;
        long completionTokens = 0;
        long cacheHits = 0;
        BigDecimal cost = BigDecimal.ZERO;
        for (RequestLogRepository.Row row : rows) {
            if (row.costUsd() != null) {
                cost = cost.add(row.costUsd());
            }
            if ("ok".equals(row.status()) || "cache_hit".equals(row.status())) {
                requests++;
                promptTokens += valueOrZero(row.promptTokens());
                completionTokens += valueOrZero(row.completionTokens());
            }
            if ("cache_hit".equals(row.status())) {
                cacheHits++;
            }
        }
        return new UsageSummary(key, start, end, requests, promptTokens, completionTokens, cost, cacheHits);
    }

    // The newest request log rows first. A missing key returns rows for every key.
    @GetMapping("/logs")
    public List<RequestLogRepository.Row> logs(
            @RequestParam(required = false) String key,
            @RequestParam(defaultValue = "50") int limit) {
        return logs.recent(key, Math.max(1, Math.min(limit, MAX_LOG_LIMIT)));
    }

    // Hit rate for one key, or for every key when no key is given.
    // A hit is a cache_hit row. A miss is an ok row, which means the request went to a provider.
    @GetMapping("/cache/stats")
    public CacheStats cacheStats(@RequestParam(required = false) String key) {
        RequestLogRepository.CacheCounts counts = logs.cacheCounts(key);
        long total = counts.hits() + counts.misses();
        double hitRate = total == 0 ? 0 : (double) counts.hits() / total;
        return new CacheStats(key, counts.hits(), counts.misses(), hitRate);
    }

    // Says which tier "auto" would pick for a prompt, without calling any provider.
    @PostMapping("/routing/classify")
    public DifficultyClassifier.Decision classify(@RequestBody ClassifyRequest request) {
        return classifier.classify(request.prompt());
    }

    private static void requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", "The key parameter is required");
        }
    }

    private static long valueOrZero(Integer value) {
        return value == null ? 0 : value;
    }
}
