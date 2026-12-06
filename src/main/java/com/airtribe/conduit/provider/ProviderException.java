package com.airtribe.conduit.provider;

// Thrown when a provider cannot answer: it is down, too slow, or returned an error.
// Having our own exception type lets Conduit tell "the provider failed" apart from a bug in our code.
// Later, retries and failover will catch this exception and decide what to do next.
public class ProviderException extends RuntimeException {

    public ProviderException(String message) {
        super(message);
    }
}
