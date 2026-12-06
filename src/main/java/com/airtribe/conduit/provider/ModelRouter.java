package com.airtribe.conduit.provider;

import com.airtribe.conduit.routing.AliasStore;
import java.util.List;
import org.springframework.stereotype.Component;

// Turns the model name a client sent (such as "fast") into the ordered list of targets to try.
// A target is one provider plus the model that provider should serve, written as "provider/model"
// in the configuration. The first target is the primary, the rest are fallbacks in order.
// The router only decides the order. It does not call any provider, that is the next layer's job.
@Component
public class ModelRouter {

    // One place to try: which provider to call, and which model name to ask it for.
    public record Target(ChatProvider provider, String model) {

        // The label shown to clients in the x-conduit-provider header, such as "alpha/alpha-small".
        public String label() {
            return provider.name() + "/" + model;
        }
    }

    private final AliasStore aliases;
    private final ProviderRegistry providers;

    public ModelRouter(AliasStore aliases, ProviderRegistry providers) {
        this.aliases = aliases;
        this.providers = providers;
    }

    // Returns the targets for this alias, in the order to try them.
    // Throws IllegalArgumentException if the alias is not configured.
    public List<Target> route(String model) {
        List<String> entries = aliases.targets(model)
                .orElseThrow(() -> new IllegalArgumentException("Unknown model: " + model));
        return entries.stream().map(this::toTarget).toList();
    }

    // Splits "alpha/alpha-small" into the provider "alpha" and the model "alpha-small".
    private Target toTarget(String entry) {
        String[] parts = entry.split("/", 2);
        if (parts.length != 2) {
            throw new IllegalStateException("Alias target must look like provider/model: " + entry);
        }
        return new Target(providers.get(parts[0]), parts[1]);
    }
}
