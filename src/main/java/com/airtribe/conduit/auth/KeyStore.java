package com.airtribe.conduit.auth;

import com.airtribe.conduit.routing.AliasStore;
import com.airtribe.conduit.store.KeyRepository;
import com.airtribe.conduit.store.TenantRepository;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

// Holds the virtual keys the gateway accepts.
// The database keeps every key, including revoked ones. The map holds only the active keys, so each
// request looks up its key in memory, without a database call.
// On the first start the keys come from data/seed_keys.json. After that, the admin API creates and revokes them.
@Component
// The schema must exist before this reads the database. Spring Boot creates it with this bean.
@DependsOn("dataSourceScriptDatabaseInitializer")
public class KeyStore {

    // Matches the top level of seed_keys.json, which wraps the keys in a "tenants" list.
    // The "_comment" entry is not needed by the app, so unknown fields are ignored.
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SeedFile(List<VirtualKey> tenants) {
    }

    private static final String ACTIVE = "active";
    private static final String REVOKED = "revoked";

    // Random keys come from a secure random source, so they cannot be guessed.
    private static final SecureRandom RANDOM = new SecureRandom();

    private final KeyRepository keys;
    private final TenantRepository tenants;
    private final AliasStore aliases;

    // Maps each active virtual key string to its record, for fast lookups.
    private final Map<String, VirtualKey> active = new ConcurrentHashMap<>();

    public KeyStore(KeyRepository keys, TenantRepository tenants, AliasStore aliases, ObjectMapper mapper,
                    @Value("${conduit.seed-keys-file}") String seedFile) {
        this.keys = keys;
        this.tenants = tenants;
        this.aliases = aliases;
        if (keys.count() == 0) {
            seed(mapper, Path.of(seedFile));
        }
        for (KeyRepository.Stored stored : keys.findAll()) {
            if (ACTIVE.equals(stored.status())) {
                active.put(stored.key().virtualKey(), stored.key());
            }
        }
    }

    // Returns the active key record for this secret string, or empty if the key is unknown or revoked.
    public Optional<VirtualKey> find(String virtualKey) {
        if (virtualKey == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(active.get(virtualKey));
    }

    // Every key, active or revoked, for the admin API.
    public List<KeyRepository.Stored> list() {
        return keys.findAll();
    }

    // Creates a key with a new random secret. The caller must check the tenant and the allowlist first.
    public synchronized KeyRepository.Stored create(String team, BigDecimal monthlyBudgetUsd,
                                                    VirtualKey.RateLimit rateLimit, List<String> modelAllowlist,
                                                    VirtualKey.SemanticCache semanticCache) {
        byte[] bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        VirtualKey key = new VirtualKey("prism-sk-" + HexFormat.of().formatHex(bytes), team, monthlyBudgetUsd,
                rateLimit, List.copyOf(modelAllowlist), semanticCache);
        Instant now = Instant.now();
        keys.insert(key, ACTIVE, now);
        active.put(key.virtualKey(), key);
        return new KeyRepository.Stored(key, ACTIVE, now.toString());
    }

    // Stops a key from being accepted. Its row stays in the database, so old logs still point at a real key.
    public synchronized boolean revoke(String virtualKey) {
        if (active.remove(virtualKey) == null) {
            return false;
        }
        keys.setStatus(virtualKey, REVOKED);
        return true;
    }

    // Reads the seed file into the database. It fails at startup if the file is missing or broken,
    // so a bad configuration is found immediately instead of on the first request.
    private void seed(ObjectMapper mapper, Path path) {
        SeedFile seed;
        try {
            seed = mapper.readValue(path.toFile(), SeedFile.class);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read seed keys file: " + path, e);
        }
        Instant now = Instant.now();
        for (VirtualKey key : seed.tenants()) {
            if (!tenants.exists(key.team())) {
                tenants.insert(key.team(), now);
            }
            // A duplicate key string is a primary key violation, so the app refuses to start with a clear error.
            keys.insert(key, ACTIVE, now);
        }
    }
}
