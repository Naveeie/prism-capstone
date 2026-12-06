package com.airtribe.conduit.error;

import org.springframework.http.HttpStatus;

// An error the client should see, with its HTTP status and a short reason, such as "budget_exceeded".
// GatewayErrorHandler turns it into the documented error body, so every rejection looks the same.
public class GatewayException extends RuntimeException {

    private final HttpStatus status;
    private final String type;

    public GatewayException(HttpStatus status, String type, String message) {
        super(message);
        this.status = status;
        this.type = type;
    }

    public HttpStatus status() {
        return status;
    }

    public String type() {
        return type;
    }
}
