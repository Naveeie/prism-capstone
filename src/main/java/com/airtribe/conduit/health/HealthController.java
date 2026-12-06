package com.airtribe.conduit.health;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

// A controller handles incoming HTTP requests and returns the response.
// @RestController means the return value is sent as JSON automatically.
@RestController
public class HealthController {

    // Responds to GET /health. Monitoring tools and humans use it to check the app is running.
    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}
