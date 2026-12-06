package com.airtribe.conduit.admin;

import static com.airtribe.conduit.TestHttp.ADMIN;
import static com.airtribe.conduit.TestHttp.bearer;
import static com.airtribe.conduit.TestHttp.chat;
import static com.airtribe.conduit.TestHttp.json;
import static com.airtribe.conduit.TestHttp.send;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

// Tests the admin API over HTTP: keys, tenants, aliases, usage, logs, cache stats, and providers.
// The database is a temporary file, so the real data/conduit.db is never touched.
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class AdminApiTest {

    private static final String RESEARCH_KEY = "prism-sk-research-4d5e6f";
    private static final String SEARCH_KEY = "prism-sk-search-1a2b3c";

    @TempDir
    static Path folder;

    @DynamicPropertySource
    static void useTemporaryDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + folder.resolve("admin.db"));
    }

    @LocalServerPort
    private int port;

    @Test
    void adminRoutesRefuseAMissingOrWrongToken() throws Exception {
        HttpResponse<String> none = send(port, "GET", "/admin/keys", null, null);
        assertThat(none.statusCode()).isEqualTo(401);
        assertThat(json(none).at("/error/type").asText()).isEqualTo("authentication_error");

        HttpResponse<String> wrong = send(port, "GET", "/admin/keys", bearer("not-the-token"), null);
        assertThat(wrong.statusCode()).isEqualTo(401);
    }

    @Test
    void aKeyCanBeCreatedUsedAndRevokedThroughTheApi() throws Exception {
        String key = newKey("research", "fast").get("virtual_key").asText();
        assertThat(key).startsWith("prism-sk-");

        assertThat(chat(port, key, "fast", "Hello from a new key").statusCode()).isEqualTo(200);

        assertThat(send(port, "DELETE", "/admin/keys/" + key, ADMIN, null).statusCode()).isEqualTo(200);
        assertThat(chat(port, key, "fast", "Still there?").statusCode()).isEqualTo(401);
    }

    @Test
    void aKeyIsRefusedWhenItsTenantOrModelIsUnknown() throws Exception {
        String noTenant = """
                {"team": "nobody", "monthly_budget_usd": 5, "rate_limit": {"requests_per_minute": 30},
                 "model_allowlist": ["fast"]}
                """;
        HttpResponse<String> unknownTenant = send(port, "POST", "/admin/keys", ADMIN, noTenant);
        assertThat(unknownTenant.statusCode()).isEqualTo(400);
        assertThat(json(unknownTenant).at("/error/message").asText()).contains("Tenant does not exist");

        String unknownModel = """
                {"team": "research", "monthly_budget_usd": 5, "rate_limit": {"requests_per_minute": 30},
                 "model_allowlist": ["gpt-9"]}
                """;
        HttpResponse<String> badModel = send(port, "POST", "/admin/keys", ADMIN, unknownModel);
        assertThat(badModel.statusCode()).isEqualTo(400);
        assertThat(json(badModel).at("/error/message").asText()).contains("Unknown model");
    }

    @Test
    void anAliasChangeTakesEffectOnTheNextRequest() throws Exception {
        try {
            HttpResponse<String> put = send(port, "PUT", "/admin/aliases/fast", ADMIN,
                    "{\"targets\": [\"beta/beta-small\"]}");
            assertThat(put.statusCode()).isEqualTo(200);

            HttpResponse<String> answer = chat(port, RESEARCH_KEY, "fast", "Which provider am I?");
            assertThat(answer.headers().firstValue("x-conduit-provider")).hasValue("beta/beta-small");
        } finally {
            send(port, "PUT", "/admin/aliases/fast", ADMIN,
                    "{\"targets\": [\"alpha/alpha-small\", \"beta/beta-small\"]}");
        }
    }

    @Test
    void anAliasWithAnUnknownProviderIsRefused() throws Exception {
        HttpResponse<String> put = send(port, "PUT", "/admin/aliases/fast", ADMIN,
                "{\"targets\": [\"gamma/gamma-small\"]}");

        assertThat(put.statusCode()).isEqualTo(400);
        assertThat(json(put).at("/error/message").asText()).contains("Unknown provider");
    }

    @Test
    void aTenantWithKeysCannotBeDeletedAndDuplicatesAreRefused() throws Exception {
        assertThat(send(port, "DELETE", "/admin/tenants/research", ADMIN, null).statusCode()).isEqualTo(409);

        assertThat(send(port, "POST", "/admin/tenants", ADMIN, "{\"name\": \"temp-team\"}").statusCode())
                .isEqualTo(201);
        assertThat(send(port, "POST", "/admin/tenants", ADMIN, "{\"name\": \"temp-team\"}").statusCode())
                .isEqualTo(409);
        assertThat(send(port, "DELETE", "/admin/tenants/temp-team", ADMIN, null).statusCode()).isEqualTo(200);
    }

    @Test
    void usageAddsUpToTheCostAndTokensTheClientsReceived() throws Exception {
        String key = newKey("research", "fast").get("virtual_key").asText();
        BigDecimal headerTotal = BigDecimal.ZERO;
        long promptTokens = 0;
        long completionTokens = 0;
        for (String question : List.of("First question about queues", "Second question about caches",
                "Third question about logs")) {
            HttpResponse<String> answer = chat(port, key, "fast", question);
            assertThat(answer.statusCode()).isEqualTo(200);
            headerTotal = headerTotal.add(new BigDecimal(answer.headers().firstValue("x-conduit-cost-usd").orElseThrow()));
            JsonNode usage = json(answer).get("usage");
            promptTokens += usage.get("prompt_tokens").asLong();
            completionTokens += usage.get("completion_tokens").asLong();
        }

        JsonNode summary = json(send(port, "GET", "/admin/usage?key=" + key, ADMIN, null));
        assertThat(summary.get("requests").asLong()).isEqualTo(3);
        assertThat(summary.get("cost_usd").decimalValue()).isEqualByComparingTo(headerTotal);
        assertThat(summary.get("prompt_tokens").asLong()).isEqualTo(promptTokens);
        assertThat(summary.get("completion_tokens").asLong()).isEqualTo(completionTokens);
    }

    @Test
    void logsRecordTheRouteReasonForAuto() throws Exception {
        chat(port, RESEARCH_KEY, "auto", "Prove that the square root of 2 is irrational.");

        JsonNode newest = json(send(port, "GET", "/admin/logs?key=" + RESEARCH_KEY + "&limit=1", ADMIN, null)).get(0);
        assertThat(newest.get("requested_model").asText()).isEqualTo("auto");
        assertThat(newest.get("route_reason").asText()).startsWith("smart: matched");
    }

    @Test
    void cacheStatsCountOneMissThenOneHit() throws Exception {
        String question = "How do I reset my dashboard password?";
        chat(port, SEARCH_KEY, "fast", question);
        chat(port, SEARCH_KEY, "fast", question);

        JsonNode stats = json(send(port, "GET", "/admin/cache/stats?key=" + SEARCH_KEY, ADMIN, null));
        assertThat(stats.get("hits").asLong()).isEqualTo(1);
        assertThat(stats.get("misses").asLong()).isEqualTo(1);
        assertThat(stats.get("hit_rate").asDouble()).isEqualTo(0.5);
    }

    @Test
    void aProviderCanBeTakenDownAndTrafficMovesToTheBackup() throws Exception {
        try {
            assertThat(send(port, "POST", "/admin/providers/alpha/config", ADMIN, "{\"mode\": \"down\"}")
                    .statusCode()).isEqualTo(200);

            JsonNode health = json(send(port, "GET", "/admin/providers/health", ADMIN, null));
            assertThat(health.get(0).get("name").asText()).isEqualTo("alpha");
            assertThat(health.get(0).get("mode").asText()).isEqualTo("down");

            HttpResponse<String> answer = chat(port, RESEARCH_KEY, "fast", "Are you still there?");
            assertThat(answer.statusCode()).isEqualTo(200);
            assertThat(answer.headers().firstValue("x-conduit-provider")).hasValue("beta/beta-small");
            assertThat(answer.headers().firstValue("x-conduit-fallback")).hasValue("true");
        } finally {
            send(port, "POST", "/admin/providers/alpha/config", ADMIN, "{\"mode\": \"up\"}");
        }
    }

    // Creates a key with a large budget and the cache off, and returns the key record as the API shows it.
    private JsonNode newKey(String team, String model) throws Exception {
        String body = """
                {"team": "%s", "monthly_budget_usd": 10, "rate_limit": {"requests_per_minute": 300},
                 "model_allowlist": ["%s"], "semantic_cache": {"enabled": false}}
                """.formatted(team, model);
        HttpResponse<String> created = send(port, "POST", "/admin/keys", ADMIN, body);
        assertThat(created.statusCode()).isEqualTo(201);
        return json(created);
    }
}
