package com.airtribe.conduit.store;

import com.airtribe.conduit.auth.VirtualKey;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

// Saves virtual keys in the database, so keys created through the admin API survive a restart.
@Repository
public class KeyRepository {

    // A key as stored, with the fields the key record does not hold.
    public record Stored(VirtualKey key, String status, String createdAt) {
    }

    private final JdbcTemplate jdbc;

    public KeyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count() {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM virtual_keys", Long.class);
        return total == null ? 0 : total;
    }

    public void insert(VirtualKey key, String status, Instant createdAt) {
        jdbc.update(
                "INSERT INTO virtual_keys (virtual_key, team, monthly_budget_usd, requests_per_minute, "
                        + "tokens_per_minute, model_allowlist, semantic_cache_enabled, similarity_threshold, "
                        + "status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                key.virtualKey(),
                key.team(),
                key.monthlyBudgetUsd().toPlainString(),
                key.rateLimit().requestsPerMinute(),
                key.rateLimit().tokensPerMinute(),
                String.join(",", key.modelAllowlist()),
                key.semanticCache().enabled() ? 1 : 0,
                key.semanticCache().similarityThreshold(),
                status,
                createdAt.toString());
    }

    public List<Stored> findAll() {
        return jdbc.query("SELECT * FROM virtual_keys ORDER BY created_at, virtual_key", KeyRepository::toStored);
    }

    public void setStatus(String virtualKey, String status) {
        jdbc.update("UPDATE virtual_keys SET status = ? WHERE virtual_key = ?", status, virtualKey);
    }

    private static Stored toStored(ResultSet rs, int row) throws SQLException {
        // SQLite returns whichever number type fits the value, so read these as Number.
        Object tokensPerMinute = rs.getObject("tokens_per_minute");
        Object threshold = rs.getObject("similarity_threshold");
        VirtualKey key = new VirtualKey(
                rs.getString("virtual_key"),
                rs.getString("team"),
                new BigDecimal(rs.getString("monthly_budget_usd")),
                new VirtualKey.RateLimit(
                        rs.getInt("requests_per_minute"),
                        tokensPerMinute == null ? null : ((Number) tokensPerMinute).intValue()),
                Arrays.asList(rs.getString("model_allowlist").split(",")),
                new VirtualKey.SemanticCache(
                        rs.getInt("semantic_cache_enabled") == 1,
                        threshold == null ? null : ((Number) threshold).doubleValue()));
        return new Stored(key, rs.getString("status"), rs.getString("created_at"));
    }
}
