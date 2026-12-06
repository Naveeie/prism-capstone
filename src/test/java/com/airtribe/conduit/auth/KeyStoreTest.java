package com.airtribe.conduit.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.airtribe.conduit.config.RoutingProperties;
import com.airtribe.conduit.provider.ProviderRegistry;
import com.airtribe.conduit.routing.AliasStore;
import com.airtribe.conduit.store.AliasRepository;
import com.airtribe.conduit.store.KeyRepository;
import com.airtribe.conduit.store.TenantRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

// Tests the key store against a temporary database. "Restarting" means building a new KeyStore on the same file.
class KeyStoreTest {

    // Same JSON settings as the running app: snake_case field names.
    private static final ObjectMapper MAPPER =
            new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

    @TempDir
    Path folder;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:sqlite:" + folder.resolve("test.db"));
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void loadsEveryKeyFromTheSeedFileOnTheFirstStart() {
        KeyStore store = store("data/seed_keys.json");

        assertThat(store.find("prism-sk-search-1a2b3c")).isPresent();
        assertThat(store.find("prism-sk-research-4d5e6f")).isPresent();
        assertThat(store.find("prism-sk-free-7g8h9i")).isPresent();
        assertThat(store.find("prism-sk-budget-demo-0j1k2l")).isPresent();
    }

    @Test
    void readsTheFieldsOfAKey() {
        VirtualKey research = store("data/seed_keys.json").find("prism-sk-research-4d5e6f").orElseThrow();

        assertThat(research.team()).isEqualTo("research");
        assertThat(research.rateLimit().requestsPerMinute()).isEqualTo(300);
        assertThat(research.allows("smart")).isTrue();
        assertThat(research.semanticCache().enabled()).isFalse();
    }

    @Test
    void returnsEmptyForUnknownOrNullKeys() {
        KeyStore store = store("data/seed_keys.json");

        assertThat(store.find("prism-sk-made-up")).isEmpty();
        assertThat(store.find(null)).isEmpty();
    }

    @Test
    void aSecondStartKeepsTheDatabaseAndDoesNotReseed() {
        store("data/seed_keys.json").revoke("prism-sk-budget-demo-0j1k2l");

        // The seed file is not read again, so the revoked key stays revoked after a restart.
        assertThat(store("data/seed_keys.json").find("prism-sk-budget-demo-0j1k2l")).isEmpty();
    }

    @Test
    void aCreatedKeyWorksAndSurvivesARestart() {
        KeyStore store = store("data/seed_keys.json");

        KeyRepository.Stored created = store.create("search", new BigDecimal("12.50"),
                new VirtualKey.RateLimit(30, null), List.of("fast"),
                new VirtualKey.SemanticCache(false, null));
        String secret = created.key().virtualKey();

        assertThat(secret).startsWith("prism-sk-");
        assertThat(store.find(secret)).isPresent();
        assertThat(store("data/seed_keys.json").find(secret)).isPresent();
    }

    @Test
    void aRevokedKeyIsRefusedAndKeptInTheList() {
        KeyStore store = store("data/seed_keys.json");

        assertThat(store.revoke("prism-sk-free-7g8h9i")).isTrue();

        assertThat(store.find("prism-sk-free-7g8h9i")).isEmpty();
        assertThat(store.list())
                .anySatisfy(stored -> {
                    assertThat(stored.key().virtualKey()).isEqualTo("prism-sk-free-7g8h9i");
                    assertThat(stored.status()).isEqualTo("revoked");
                });
    }

    @Test
    void refusesToStartWhenTheFileIsMissing() {
        assertThatThrownBy(() -> store("data/does-not-exist.json"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot read seed keys file");
    }

    @Test
    void refusesToStartWhenTwoKeysAreTheSame() throws Exception {
        String duplicate = """
                {"tenants": [
                  {"virtual_key": "same", "team": "a", "monthly_budget_usd": 1,
                   "rate_limit": {"requests_per_minute": 1}, "model_allowlist": ["fast"],
                   "semantic_cache": {"enabled": false}},
                  {"virtual_key": "same", "team": "b", "monthly_budget_usd": 1,
                   "rate_limit": {"requests_per_minute": 1}, "model_allowlist": ["fast"],
                   "semantic_cache": {"enabled": false}}
                ]}
                """;
        Path file = folder.resolve("dup.json");
        Files.writeString(file, duplicate);

        // The database refuses the second row with the same primary key, so the start fails.
        assertThatThrownBy(() -> store(file.toString()))
                .isInstanceOf(DataAccessException.class);
    }

    // Builds a key store on the temporary database, the way Spring does at startup.
    private KeyStore store(String seedFile) {
        AliasStore aliases = new AliasStore(
                new AliasRepository(jdbc),
                new RoutingProperties(Map.of(
                        "fast", List.of("alpha/alpha-small", "beta/beta-small"),
                        "smart", List.of("alpha/alpha-large", "beta/beta-large")),
                        2000, 2, 100),
                new ProviderRegistry());
        return new KeyStore(new KeyRepository(jdbc), new TenantRepository(jdbc), aliases, MAPPER, seedFile);
    }
}
