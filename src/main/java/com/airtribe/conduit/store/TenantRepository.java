package com.airtribe.conduit.store;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

// Saves tenants: the teams that own virtual keys.
@Repository
public class TenantRepository {

    // One tenant, as the admin API shows it.
    public record Tenant(String name, String createdAt) {
    }

    private final JdbcTemplate jdbc;

    public TenantRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count() {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM tenants", Long.class);
        return total == null ? 0 : total;
    }

    public boolean exists(String name) {
        Long found = jdbc.queryForObject("SELECT COUNT(*) FROM tenants WHERE name = ?", Long.class, name);
        return found != null && found > 0;
    }

    public void insert(String name, Instant createdAt) {
        jdbc.update("INSERT INTO tenants (name, created_at) VALUES (?, ?)", name, createdAt.toString());
    }

    public List<Tenant> findAll() {
        return jdbc.query("SELECT name, created_at FROM tenants ORDER BY name",
                (rs, row) -> new Tenant(rs.getString("name"), rs.getString("created_at")));
    }

    public boolean delete(String name) {
        return jdbc.update("DELETE FROM tenants WHERE name = ?", name) > 0;
    }
}
