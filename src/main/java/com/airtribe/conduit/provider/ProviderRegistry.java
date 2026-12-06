package com.airtribe.conduit.provider;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

// Holds every provider the gateway can use, keyed by name.
// @Component tells Spring to create this object once at startup and share it wherever it is needed.
// Other code asks the registry for a provider by name instead of creating providers itself.
@Component
public class ProviderRegistry {

    // LinkedHashMap keeps providers in the order they were added, which makes output predictable.
    private final Map<String, ChatProvider> providers = new LinkedHashMap<>();

    public ProviderRegistry() {
        // Two mock providers named after the course's sample config. Their speeds differ on purpose.
        register(new MockProvider("alpha", 50));
        register(new MockProvider("beta", 80));
    }

    private void register(ChatProvider provider) {
        providers.put(provider.name(), provider);
    }

    // Returns the provider with this name, or fails clearly if no provider has that name.
    public ChatProvider get(String name) {
        ChatProvider provider = providers.get(name);
        if (provider == null) {
            throw new IllegalArgumentException("Unknown provider: " + name);
        }
        return provider;
    }

    // Returns every registered provider, for example to show them in the ops console.
    public Collection<ChatProvider> all() {
        return providers.values();
    }
}
