package com.airtribe.conduit.admin;

import com.airtribe.conduit.error.GatewayException;
import com.airtribe.conduit.provider.ChatProvider;
import com.airtribe.conduit.provider.MockProvider;
import com.airtribe.conduit.provider.ProviderRegistry;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Admin API for providers. The demo uses it to take a mock provider down and bring it back.
// Health here is the mode the provider is set to. It is not measured from traffic yet.
@RestController
@RequestMapping("/admin/providers")
public class ProviderAdminController {

    public record ProviderHealth(String name, String mode, boolean healthy) {
    }

    // mode is "up" or "down". Down makes every call to this provider fail at once.
    public record ProviderMode(String mode) {
    }

    private final ProviderRegistry providers;

    public ProviderAdminController(ProviderRegistry providers) {
        this.providers = providers;
    }

    @GetMapping("/health")
    public List<ProviderHealth> health() {
        return providers.all().stream()
                .map(provider -> {
                    boolean down = isDown(provider);
                    return new ProviderHealth(provider.name(), down ? "down" : "up", !down);
                })
                .toList();
    }

    @PostMapping("/{name}/config")
    public Map<String, String> setMode(@PathVariable String name, @RequestBody ProviderMode request) {
        ChatProvider provider;
        try {
            provider = providers.get(name);
        } catch (IllegalArgumentException e) {
            throw new GatewayException(HttpStatus.NOT_FOUND, "not_found_error", e.getMessage());
        }
        if (!(provider instanceof MockProvider mock)) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error",
                    "Only mock providers can be switched from the admin API");
        }
        if (!"up".equals(request.mode()) && !"down".equals(request.mode())) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", "mode must be up or down");
        }
        mock.setFailing("down".equals(request.mode()));
        return Map.of("name", name, "mode", request.mode());
    }

    private static boolean isDown(ChatProvider provider) {
        return provider instanceof MockProvider mock && mock.isFailing();
    }
}
