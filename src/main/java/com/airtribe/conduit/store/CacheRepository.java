package com.airtribe.conduit.store;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

// Saves and finds cached answers in SQLite, so they survive a restart.
@Repository
public class CacheRepository {

    // One saved answer, with the question as numbers so it can be compared with a new question.
    public record Entry(long id, float[] promptEmbedding, String response, int promptTokens, int completionTokens) {
    }

    private final JdbcTemplate jdbc;

    public CacheRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String virtualKey, String model, float[] promptEmbedding, String response,
                       int promptTokens, int completionTokens, Instant createdAt) {
        jdbc.update(
                "INSERT INTO cache_entries (virtual_key, model, prompt_embedding, response, "
                        + "prompt_tokens, completion_tokens, hit_count, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 0, ?)",
                virtualKey, model, toText(promptEmbedding), response,
                promptTokens, completionTokens, createdAt.toString());
    }

    // Only the entries that belong to this key and this model name. Other keys' answers are never loaded.
    public List<Entry> entriesFor(String virtualKey, String model) {
        return jdbc.query(
                "SELECT id, prompt_embedding, response, prompt_tokens, completion_tokens "
                        + "FROM cache_entries WHERE virtual_key = ? AND model = ?",
                (rs, rowNum) -> new Entry(
                        rs.getLong("id"),
                        fromText(rs.getString("prompt_embedding")),
                        rs.getString("response"),
                        rs.getInt("prompt_tokens"),
                        rs.getInt("completion_tokens")),
                virtualKey, model);
    }

    public void recordHit(long id) {
        jdbc.update("UPDATE cache_entries SET hit_count = hit_count + 1 WHERE id = ?", id);
    }

    private static String toText(float[] values) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(values[i]);
        }
        return text.toString();
    }

    private static float[] fromText(String text) {
        String[] parts = text.split(",");
        float[] values = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            values[i] = Float.parseFloat(parts[i]);
        }
        return values;
    }
}
