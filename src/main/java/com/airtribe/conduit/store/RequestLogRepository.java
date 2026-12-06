package com.airtribe.conduit.store;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

// Saves one row per request, so any request can be looked up later and explained.
@Repository
public class RequestLogRepository {

    // Everything we record about one request. Fields that do not apply, such as the provider
    // for a rejected request, are null.
    public record Entry(
            String virtualKey,
            String requestedModel,
            String resolvedProvider,
            String status,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal costUsd,
            Boolean fallback,
            long latencyMs,
            String routeReason,
            Instant createdAt) {
    }

    private final JdbcTemplate jdbc;

    public RequestLogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Entry entry) {
        jdbc.update(
                "INSERT INTO request_log (virtual_key, requested_model, resolved_provider, status, "
                        + "prompt_tokens, completion_tokens, cost_usd, fallback, latency_ms, route_reason, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                entry.virtualKey(),
                entry.requestedModel(),
                entry.resolvedProvider(),
                entry.status(),
                entry.promptTokens(),
                entry.completionTokens(),
                entry.costUsd() == null ? null : entry.costUsd().toPlainString(),
                entry.fallback() == null ? null : (entry.fallback() ? 1 : 0),
                entry.latencyMs(),
                entry.routeReason(),
                entry.createdAt().toString());
    }

    // The most recent entries first, for looking at traffic.
    public List<String> recentStatuses(String virtualKey, int limit) {
        return jdbc.queryForList(
                "SELECT status FROM request_log WHERE virtual_key = ? ORDER BY id DESC LIMIT ?",
                String.class, virtualKey, limit);
    }

    // One stored row, as the admin API shows it.
    public record Row(
            long id,
            String virtualKey,
            String requestedModel,
            String resolvedProvider,
            String status,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal costUsd,
            Boolean fallback,
            Long latencyMs,
            String routeReason,
            String createdAt) {
    }

    // The newest rows first. A null virtualKey means every key.
    public List<Row> recent(String virtualKey, int limit) {
        return jdbc.query(
                "SELECT * FROM request_log WHERE (? IS NULL OR virtual_key = ?) ORDER BY id DESC LIMIT ?",
                RequestLogRepository::toRow, virtualKey, virtualKey, limit);
    }

    // Rows for one key created in [from, to). Timestamps are ISO-8601 UTC text, which sorts correctly.
    public List<Row> between(String virtualKey, Instant from, Instant to) {
        return jdbc.query(
                "SELECT * FROM request_log WHERE virtual_key = ? AND created_at >= ? AND created_at < ? ORDER BY id",
                RequestLogRepository::toRow, virtualKey, from.toString(), to.toString());
    }

    // How many requests were served from the cache, and how many went to a provider.
    // A null virtualKey counts every key.
    public record CacheCounts(long hits, long misses) {
    }

    public CacheCounts cacheCounts(String virtualKey) {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(CASE WHEN status = 'cache_hit' THEN 1 ELSE 0 END), 0) AS hits, "
                        + "COALESCE(SUM(CASE WHEN status = 'ok' THEN 1 ELSE 0 END), 0) AS misses "
                        + "FROM request_log WHERE (? IS NULL OR virtual_key = ?)",
                (rs, row) -> new CacheCounts(rs.getLong("hits"), rs.getLong("misses")),
                virtualKey, virtualKey);
    }

    private static Row toRow(ResultSet rs, int rowNum) throws SQLException {
        String cost = rs.getString("cost_usd");
        int fallback = rs.getInt("fallback");
        Integer prompt = rs.getObject("prompt_tokens") == null ? null : rs.getInt("prompt_tokens");
        Integer completion = rs.getObject("completion_tokens") == null ? null : rs.getInt("completion_tokens");
        Long latency = rs.getObject("latency_ms") == null ? null : rs.getLong("latency_ms");
        return new Row(
                rs.getLong("id"),
                rs.getString("virtual_key"),
                rs.getString("requested_model"),
                rs.getString("resolved_provider"),
                rs.getString("status"),
                prompt,
                completion,
                cost == null ? null : new BigDecimal(cost),
                rs.getObject("fallback") == null ? null : fallback == 1,
                latency,
                rs.getString("route_reason"),
                rs.getString("created_at"));
    }
}
