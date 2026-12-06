package com.airtribe.conduit.admin;

import com.airtribe.conduit.auth.KeyStore;
import com.airtribe.conduit.auth.VirtualKey;
import com.airtribe.conduit.error.GatewayException;
import com.airtribe.conduit.routing.AliasStore;
import com.airtribe.conduit.store.KeyRepository;
import com.airtribe.conduit.store.TenantRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// Admin API for virtual keys: list, create, and revoke.
// Keys are shown in full, because the admin needs them to give to a team. Only the admin token can call this.
@RestController
@RequestMapping("/admin/keys")
public class KeyAdminController {

    // One key as the API shows it: the key's fields plus its status.
    public record KeyView(
            String virtualKey,
            String team,
            BigDecimal monthlyBudgetUsd,
            VirtualKey.RateLimit rateLimit,
            List<String> modelAllowlist,
            VirtualKey.SemanticCache semanticCache,
            String status,
            String createdAt) {

        static KeyView from(KeyRepository.Stored stored) {
            VirtualKey key = stored.key();
            return new KeyView(key.virtualKey(), key.team(), key.monthlyBudgetUsd(), key.rateLimit(),
                    key.modelAllowlist(), key.semanticCache(), stored.status(), stored.createdAt());
        }
    }

    // The body for creating a key. semanticCache may be left out, which means the cache is off.
    public record CreateKeyRequest(
            String team,
            BigDecimal monthlyBudgetUsd,
            VirtualKey.RateLimit rateLimit,
            List<String> modelAllowlist,
            VirtualKey.SemanticCache semanticCache) {
    }

    private final KeyStore keys;
    private final TenantRepository tenants;
    private final AliasStore aliases;

    public KeyAdminController(KeyStore keys, TenantRepository tenants, AliasStore aliases) {
        this.keys = keys;
        this.tenants = tenants;
        this.aliases = aliases;
    }

    @GetMapping
    public List<KeyView> list() {
        return keys.list().stream().map(KeyView::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public KeyView create(@RequestBody CreateKeyRequest request) {
        validate(request);
        VirtualKey.SemanticCache cache = request.semanticCache() != null
                ? request.semanticCache()
                : new VirtualKey.SemanticCache(false, null);
        return KeyView.from(keys.create(request.team(), request.monthlyBudgetUsd(), request.rateLimit(),
                request.modelAllowlist(), cache));
    }

    // Revoking stops the key at once. Its request logs stay in the database.
    @DeleteMapping("/{virtualKey}")
    public Map<String, String> revoke(@PathVariable String virtualKey) {
        if (!keys.revoke(virtualKey)) {
            throw new GatewayException(HttpStatus.NOT_FOUND, "not_found_error", "No active key with that value");
        }
        return Map.of("virtual_key", virtualKey, "status", "revoked");
    }

    // Refuses a key that would not work: unknown tenant, empty or unknown allowlist, bad limits.
    private void validate(CreateKeyRequest request) {
        if (request.team() == null || !tenants.exists(request.team())) {
            throw badRequest("Tenant does not exist, create it first with POST /admin/tenants");
        }
        if (request.monthlyBudgetUsd() == null || request.monthlyBudgetUsd().signum() < 0) {
            throw badRequest("monthly_budget_usd must be zero or more");
        }
        if (request.rateLimit() == null || request.rateLimit().requestsPerMinute() < 1) {
            throw badRequest("rate_limit.requests_per_minute must be at least 1");
        }
        if (request.modelAllowlist() == null || request.modelAllowlist().isEmpty()) {
            throw badRequest("model_allowlist must list at least one alias");
        }
        for (String model : request.modelAllowlist()) {
            if (!"auto".equals(model) && !aliases.names().contains(model)) {
                throw badRequest("Unknown model in model_allowlist: " + model);
            }
        }
        VirtualKey.SemanticCache cache = request.semanticCache();
        if (cache != null && cache.enabled()
                && (cache.similarityThreshold() == null
                || cache.similarityThreshold() < 0 || cache.similarityThreshold() > 1)) {
            throw badRequest("semantic_cache.similarity_threshold must be between 0 and 1 when the cache is enabled");
        }
    }

    private static GatewayException badRequest(String message) {
        return new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", message);
    }
}
