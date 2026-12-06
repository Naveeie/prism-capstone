package com.airtribe.conduit.chat;

import static com.airtribe.conduit.TestHttp.ADMIN;
import static com.airtribe.conduit.TestHttp.chat;
import static com.airtribe.conduit.TestHttp.json;
import static com.airtribe.conduit.TestHttp.send;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

// End-to-end checks of the data plane over HTTP: allowlist, rate limit under load, upstream failure, and budget.
// Each test uses its own key where the result depends on counts, so tests do not affect one another.
// The database is a temporary file, so the real data/conduit.db is never touched.
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class GatewayIntegrationTest {

    private static final String SEARCH_KEY = "prism-sk-search-1a2b3c";
    private static final String RESEARCH_KEY = "prism-sk-research-4d5e6f";
    private static final String FREE_KEY = "prism-sk-free-7g8h9i";
    private static final String BUDGET_DEMO_KEY = "prism-sk-budget-demo-0j1k2l";

    @TempDir
    static Path folder;

    @DynamicPropertySource
    static void useTemporaryDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + folder.resolve("gateway.db"));
    }

    @LocalServerPort
    private int port;

    @Test
    void allowlistRefusesAModelTheKeyCannotUseAndLogsTheRefusal() throws Exception {
        HttpResponse<String> refused = chat(port, SEARCH_KEY, "smart", "Hello");

        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(json(refused).at("/error/type").asText()).isEqualTo("model_not_allowed");
        assertThat(newestLogStatus(SEARCH_KEY)).isEqualTo("rejected_allowlist");
    }

    @Test
    void rateLimitNeverAdmitsMoreThanTheKeyLimitInABurst() throws Exception {
        // The free-tier key allows 10 requests per minute. The burst is 30 requests, all sent at once.
        int limit = 10;
        int burst = 30;
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch go = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < burst; i++) {
                int number = i;
                pool.submit(() -> {
                    go.await();
                    statuses.add(chat(port, FREE_KEY, "fast", "Burst question " + number + " about queues")
                            .statusCode());
                    return null;
                });
            }
            go.countDown();
        } // Closing the pool waits until every request has finished.

        long accepted = statuses.stream().filter(status -> status == 200).count();
        long refused = statuses.stream().filter(status -> status == 429).count();
        assertThat(statuses).hasSize(burst);
        assertThat(accepted + refused).isEqualTo(burst);
        assertThat(accepted).isLessThanOrEqualTo(limit);
        assertThat(accepted).isPositive();
    }

    @Test
    void whenEveryProviderIsDownTheClientGets502AndTheRefusalIsLogged() throws Exception {
        setProvider("alpha", "down");
        setProvider("beta", "down");
        try {
            HttpResponse<String> failed = chat(port, RESEARCH_KEY, "fast", "Will this be answered?");

            assertThat(failed.statusCode()).isEqualTo(502);
            assertThat(json(failed).at("/error/type").asText()).isEqualTo("upstream_error");
            assertThat(newestLogStatus(RESEARCH_KEY)).isEqualTo("upstream_error");
        } finally {
            setProvider("alpha", "up");
            setProvider("beta", "up");
        }

        // Once the providers are back, the same key gets an answer again.
        assertThat(chat(port, RESEARCH_KEY, "fast", "Back again?").statusCode()).isEqualTo(200);
    }

    @Test
    void theBudgetDemoKeyIsRejectedAndTheRejectionIsLogged() throws Exception {
        // The budget is smaller than the worst-case cost of one request, so the first request is refused.
        HttpResponse<String> refused = chat(port, BUDGET_DEMO_KEY, "fast", "Can I afford this?");

        assertThat(refused.statusCode()).isEqualTo(402);
        assertThat(json(refused).at("/error/type").asText()).isEqualTo("budget_exceeded");
        assertThat(newestLogStatus(BUDGET_DEMO_KEY)).isEqualTo("rejected_budget");
    }

    private String newestLogStatus(String key) throws Exception {
        JsonNode newest = json(send(port, "GET", "/admin/logs?key=" + key + "&limit=1", ADMIN, null)).get(0);
        return newest.get("status").asText();
    }

    private void setProvider(String name, String mode) throws Exception {
        HttpResponse<String> response = send(port, "POST", "/admin/providers/" + name + "/config", ADMIN,
                "{\"mode\": \"" + mode + "\"}");
        assertThat(response.statusCode()).isEqualTo(200);
    }
}
