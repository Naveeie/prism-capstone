package com.airtribe.conduit.admin;

import com.airtribe.conduit.error.GatewayException;
import com.airtribe.conduit.routing.AliasStore;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Admin API for model aliases. Changes take effect on the next request, with no restart.
@RestController
@RequestMapping("/admin/aliases")
public class AliasAdminController {

    // The body for setting an alias: its targets, in the order to try them, as provider/model entries.
    public record AliasRequest(List<String> targets) {
    }

    private final AliasStore aliases;

    public AliasAdminController(AliasStore aliases) {
        this.aliases = aliases;
    }

    @GetMapping
    public Map<String, List<String>> list() {
        return aliases.all();
    }

    // Creates the alias, or replaces its targets if it exists.
    @PutMapping("/{alias}")
    public Map<String, Object> put(@PathVariable String alias, @RequestBody AliasRequest request) {
        if (request.targets() == null || request.targets().isEmpty()) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", "targets must not be empty");
        }
        try {
            aliases.put(alias, request.targets());
        } catch (IllegalArgumentException e) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", e.getMessage());
        }
        return Map.of("alias", alias, "targets", request.targets());
    }

    @DeleteMapping("/{alias}")
    public Map<String, String> delete(@PathVariable String alias) {
        if (!aliases.remove(alias)) {
            throw new GatewayException(HttpStatus.NOT_FOUND, "not_found_error", "No alias named '" + alias + "'");
        }
        return Map.of("alias", alias, "status", "deleted");
    }
}
