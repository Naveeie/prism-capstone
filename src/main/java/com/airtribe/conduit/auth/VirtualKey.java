package com.airtribe.conduit.auth;

import java.math.BigDecimal;
import java.util.List;

// A virtual key is the credential a client team uses to call Conduit.
// It is not the provider's key. Provider keys stay inside Conduit and are never shared with clients.
//
// The field names match data/seed_keys.json. With the snake_case setting in application.properties,
// virtualKey is read from "virtual_key", modelAllowlist from "model_allowlist", and so on.
public record VirtualKey(
        String virtualKey,
        String team,
        BigDecimal monthlyBudgetUsd,
        RateLimit rateLimit,
        List<String> modelAllowlist,
        SemanticCache semanticCache) {

    // Limits on how fast the key may send requests.
    // tokensPerMinute is a good-to-have limit, so it may be absent from the file.
    public record RateLimit(int requestsPerMinute, Integer tokensPerMinute) {
    }

    // Whether answers can be reused for this key, and how similar a new question must be to reuse one.
    // similarityThreshold is only needed when enabled is true, so it may be absent.
    public record SemanticCache(boolean enabled, Double similarityThreshold) {
    }

    // Checks whether this key is allowed to use the given model name or alias.
    public boolean allows(String model) {
        return modelAllowlist.contains(model);
    }
}
