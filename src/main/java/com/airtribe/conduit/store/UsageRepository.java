package com.airtribe.conduit.store;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

// Reads and writes the monthly spending per virtual key.
// A repository is the only class that knows the SQL. The rest of the app works with plain Java values.
@Repository
public class UsageRepository {

    // Spending and token totals for one key in one month.
    public record Usage(BigDecimal spent, long requests, long promptTokens, long completionTokens) {
    }

    private final JdbcTemplate jdbc;

    public UsageRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Returns this key's totals for the month, or empty if nothing has been spent yet.
    public Optional<Usage> find(String virtualKey, YearMonth month) {
        return jdbc.query(
                "SELECT spent_usd, requests, prompt_tokens, completion_tokens "
                        + "FROM usage WHERE virtual_key = ? AND month = ?",
                (rs, row) -> new Usage(
                        new BigDecimal(rs.getString("spent_usd")),
                        rs.getLong("requests"),
                        rs.getLong("prompt_tokens"),
                        rs.getLong("completion_tokens")),
                virtualKey, month.toString())
                .stream()
                .findFirst();
    }

    // Adds one request's cost and tokens to this key's totals for the month.
    // The caller must hold the key's lock while calling this, so two updates cannot overlap.
    public void add(String virtualKey, YearMonth month, BigDecimal cost, long promptTokens, long completionTokens) {
        Usage current = find(virtualKey, month)
                .orElse(new Usage(BigDecimal.ZERO, 0, 0, 0));

        // Money is added in Java, because it is stored as text and SQL cannot add text as numbers.
        Usage updated = new Usage(
                current.spent().add(cost),
                current.requests() + 1,
                current.promptTokens() + promptTokens,
                current.completionTokens() + completionTokens);

        jdbc.update(
                "INSERT INTO usage (virtual_key, month, spent_usd, requests, prompt_tokens, completion_tokens) "
                        + "VALUES (?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (virtual_key, month) DO UPDATE SET "
                        + "spent_usd = excluded.spent_usd, requests = excluded.requests, "
                        + "prompt_tokens = excluded.prompt_tokens, completion_tokens = excluded.completion_tokens",
                virtualKey, month.toString(), updated.spent().toPlainString(),
                updated.requests(), updated.promptTokens(), updated.completionTokens());
    }
}
