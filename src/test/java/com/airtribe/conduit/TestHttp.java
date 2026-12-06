package com.airtribe.conduit;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

// Helpers shared by the tests that call a running server over HTTP, the way a real client would.
public final class TestHttp {

    // The demo admin token from application.properties.
    public static final String ADMIN = "Bearer demo-admin-token";

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    // Read decimals as BigDecimal, so money values in responses can be compared exactly.
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private TestHttp() {
    }

    public static String bearer(String token) {
        return "Bearer " + token;
    }

    public static HttpResponse<String> send(int port, String method, String path, String authorization, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body);
        return CLIENT.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }

    // Sends one non-streaming chat request with a single user message.
    public static HttpResponse<String> chat(int port, String key, String model, String question)
            throws IOException, InterruptedException {
        String body = JSON.writeValueAsString(Map.of(
                "model", model,
                "messages", List.of(Map.of("role", "user", "content", question))));
        return send(port, "POST", "/v1/chat/completions", bearer(key), body);
    }

    public static JsonNode json(HttpResponse<String> response) throws IOException {
        return JSON.readTree(response.body());
    }
}
