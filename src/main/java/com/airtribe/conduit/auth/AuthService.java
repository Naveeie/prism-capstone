package com.airtribe.conduit.auth;

import com.airtribe.conduit.error.GatewayException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

// Finds out who is calling. The Authorization header must hold a known virtual key, otherwise the call
// is refused with 401. The model allowlist check happens in the controller, after this, so that a
// refused model can be logged against the key that asked for it.
@Component
public class AuthService {

    // The standard prefix for a token in the Authorization header: "Authorization: Bearer <key>".
    private static final String BEARER_PREFIX = "Bearer ";

    private final KeyStore keys;

    public AuthService(KeyStore keys) {
        this.keys = keys;
    }

    public VirtualKey authenticate(String authorizationHeader) {
        // A missing or malformed header is treated the same as an unknown key.
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER_PREFIX)) {
            throw unauthorized();
        }
        String secret = authorizationHeader.substring(BEARER_PREFIX.length()).trim();
        return keys.find(secret).orElseThrow(AuthService::unauthorized);
    }

    private static GatewayException unauthorized() {
        return new GatewayException(HttpStatus.UNAUTHORIZED, "authentication_error", "Missing or invalid API key");
    }
}
