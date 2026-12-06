package com.airtribe.conduit.store;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

// Saves model aliases (such as fast and smart) and their provider/model targets.
@Repository
public class AliasRepository {

    // One alias as stored: the name, and its targets joined by commas.
    public record Stored(String alias, String targets) {
    }

    private final JdbcTemplate jdbc;

    public AliasRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count() {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM model_aliases", Long.class);
        return total == null ? 0 : total;
    }

    // Creates the alias, or replaces its targets if it already exists.
    public void upsert(String alias, String targets, Instant now) {
        jdbc.update(
                "INSERT INTO model_aliases (alias, targets, updated_at) VALUES (?, ?, ?) "
                        + "ON CONFLICT (alias) DO UPDATE SET targets = excluded.targets, updated_at = excluded.updated_at",
                alias, targets, now.toString());
    }

    public List<Stored> findAll() {
        return jdbc.query("SELECT alias, targets FROM model_aliases ORDER BY alias",
                (rs, row) -> new Stored(rs.getString("alias"), rs.getString("targets")));
    }

    public boolean delete(String alias) {
        return jdbc.update("DELETE FROM model_aliases WHERE alias = ?", alias) > 0;
    }
}
