package com.airtribe.conduit.config;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

// Reads the conduit.* settings from application.properties into one typed object.
// Spring fills in the values automatically, so the rest of the code can ask for
// "the fallback chain for fast" without parsing text itself.
//
// aliases: a model name a client can send (such as "fast") mapped to an ordered list of providers.
// timeoutMillis: the longest Conduit waits for one provider before giving up on it.
// maxRetries: how many extra attempts to make on the same provider after a failure.
// retryBackoffMillis: the wait before the first retry. Each later retry waits twice as long.
@ConfigurationProperties(prefix = "conduit")
public record RoutingProperties(
        Map<String, List<String>> aliases,
        long timeoutMillis,
        int maxRetries,
        long retryBackoffMillis) {
}
