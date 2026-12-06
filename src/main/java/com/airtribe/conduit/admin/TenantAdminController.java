package com.airtribe.conduit.admin;

import com.airtribe.conduit.auth.KeyStore;
import com.airtribe.conduit.error.GatewayException;
import com.airtribe.conduit.store.TenantRepository;
import java.time.Instant;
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

// Admin API for tenants, the teams that own keys. A tenant cannot be deleted while keys still point at it.
@RestController
@RequestMapping("/admin/tenants")
public class TenantAdminController {

    public record CreateTenantRequest(String name) {
    }

    private final TenantRepository tenants;
    private final KeyStore keys;

    public TenantAdminController(TenantRepository tenants, KeyStore keys) {
        this.tenants = tenants;
        this.keys = keys;
    }

    @GetMapping
    public List<TenantRepository.Tenant> list() {
        return tenants.findAll();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TenantRepository.Tenant create(@RequestBody CreateTenantRequest request) {
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", "name must not be empty");
        }
        if (tenants.exists(name)) {
            throw new GatewayException(HttpStatus.CONFLICT, "conflict_error", "Tenant '" + name + "' already exists");
        }
        Instant now = Instant.now();
        tenants.insert(name, now);
        return new TenantRepository.Tenant(name, now.toString());
    }

    @DeleteMapping("/{name}")
    public Map<String, String> delete(@PathVariable String name) {
        boolean hasKeys = keys.list().stream().anyMatch(stored -> stored.key().team().equals(name));
        if (hasKeys) {
            throw new GatewayException(HttpStatus.CONFLICT, "conflict_error",
                    "Tenant '" + name + "' still has keys. Revoke them first");
        }
        if (!tenants.delete(name)) {
            throw new GatewayException(HttpStatus.NOT_FOUND, "not_found_error", "No tenant named '" + name + "'");
        }
        return Map.of("name", name, "status", "deleted");
    }
}
