package com.airtribe.conduit.admin;

import com.airtribe.conduit.error.GatewayException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

// Guards every /admin path with one shared admin token: "Authorization: Bearer <token>".
// The token comes from conduit.admin-token, so a real deployment can set it from an environment variable.
// This is the simple demo protection the brief allows. It is not a user login system.
@Component
public class AdminAuthInterceptor implements HandlerInterceptor {

    private static final String BEARER_PREFIX = "Bearer ";

    private final byte[] token;

    public AdminAuthInterceptor(@Value("${conduit.admin-token}") String token) {
        this.token = token.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader("Authorization");
        String given = header != null && header.startsWith(BEARER_PREFIX)
                ? header.substring(BEARER_PREFIX.length()).trim()
                : "";
        // MessageDigest.isEqual compares every byte, so the time taken does not reveal how much of the token matched.
        if (MessageDigest.isEqual(token, given.getBytes(StandardCharsets.UTF_8))) {
            return true;
        }
        throw new GatewayException(HttpStatus.UNAUTHORIZED, "authentication_error", "Missing or invalid admin token");
    }
}
