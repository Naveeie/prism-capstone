package com.airtribe.conduit.routing;

import com.airtribe.conduit.config.RoutingProperties;
import com.airtribe.conduit.provider.ProviderRegistry;
import com.airtribe.conduit.store.AliasRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

// Holds the model aliases (fast, smart, ...) that the router reads on every request.
// The database is the source of truth, and the map is a copy the router can read without a database call.
// On the first start the aliases are copied from application.properties. After that, the admin API changes them.
@Component
// The schema must exist before this reads the database. Spring Boot creates it with this bean.
@DependsOn("dataSourceScriptDatabaseInitializer")
public class AliasStore {

    private final AliasRepository aliases;
    private final ProviderRegistry providers;
    private final Map<String, List<String>> current = new ConcurrentHashMap<>();

    @Autowired
    public AliasStore(AliasRepository aliases, RoutingProperties seed, ProviderRegistry providers) {
        this.aliases = aliases;
        this.providers = providers;
        if (aliases.count() == 0) {
            seed.aliases().forEach((alias, targets) ->
                    aliases.upsert(alias, String.join(",", targets), Instant.now()));
        }
        for (AliasRepository.Stored row : aliases.findAll()) {
            current.put(row.alias(), List.of(row.targets().split(",")));
        }
    }

    // The provider/model targets for an alias, in order, or empty if the alias is not configured.
    public Optional<List<String>> targets(String alias) {
        return Optional.ofNullable(current.get(alias));
    }

    public Map<String, List<String>> all() {
        return new TreeMap<>(current);
    }

    public Set<String> names() {
        return Set.copyOf(current.keySet());
    }

    // Creates an alias or replaces its targets. Each target must be provider/model with a known provider.
    public synchronized void put(String alias, List<String> targets) {
        for (String target : targets) {
            String[] parts = target.split("/", 2);
            if (parts.length != 2 || parts[1].isBlank()) {
                throw new IllegalArgumentException("Target must look like provider/model: " + target);
            }
            providers.get(parts[0]); // throws if the provider is not registered
        }
        aliases.upsert(alias, String.join(",", targets), Instant.now());
        current.put(alias, List.copyOf(targets));
    }

    public synchronized boolean remove(String alias) {
        aliases.delete(alias);
        return current.remove(alias) != null;
    }
}
