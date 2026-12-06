package com.airtribe.conduit.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.airtribe.conduit.provider.MockProvider;
import com.airtribe.conduit.provider.ProviderRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

// Tests streaming end to end: a real server on a random port, read by a real HTTP client.
// The database is a temporary file, so the real data/conduit.db is never touched.
// Uses the research key, which has the semantic cache off, so cache hits cannot change the results.
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ChatStreamingTest {

    private static final String RESEARCH_KEY = "prism-sk-research-4d5e6f";

    // Finds the text of one piece inside a "content" field of an event.
    private static final Pattern CONTENT = Pattern.compile("\"content\":\"([^\"]*)\"");

    // Long enough that the mock takes a while to finish, so timing differences are easy to see.
    private static final String LONG_QUESTION = "tell me about streaming gateways ".repeat(10).trim();

    @TempDir
    static Path folder;

    @DynamicPropertySource
    static void useTemporaryDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + folder.resolve("test.db"));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private ProviderRegistry providers;

    @Autowired
    private JdbcTemplate jdbc;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void streamEndsWithDoneAndSendsEachPieceAsAnEvent() throws Exception {
        HttpResponse<Stream<String>> response = stream("Hello streaming world");

        assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(
                type -> assertThat(type).contains("text/event-stream"));

        List<String> lines;
        try (Stream<String> body = response.body()) {
            lines = body.filter(line -> !line.isBlank()).toList();
        }

        assertThat(lines.get(lines.size() - 1)).isEqualTo("data: [DONE]");
        // Every event before [DONE] is one piece of the answer.
        List<String> pieces = lines.subList(0, lines.size() - 1);
        assertThat(pieces).allSatisfy(line -> assertThat(line).startsWith("data: {"));
        assertThat(pieces.size()).isGreaterThan(1);
    }

    @Test
    void firstPieceArrivesBeforeTheProviderFinishes() throws Exception {
        HttpResponse<Stream<String>> response = stream(LONG_QUESTION);

        long firstPieceAt = -1;
        long doneAt = -1;
        try (Stream<String> body = response.body()) {
            for (Iterator<String> lines = body.iterator(); lines.hasNext(); ) {
                String line = lines.next();
                if (line.startsWith("data: {") && firstPieceAt < 0) {
                    firstPieceAt = System.nanoTime();
                }
                if (line.equals("data: [DONE]")) {
                    doneAt = System.nanoTime();
                }
            }
        }

        // The mock waits 20 ms between words, so the answer takes well over a second. A gap of
        // at least 300 ms between the first piece and [DONE] shows the pieces were not held back.
        assertThat(firstPieceAt).isPositive();
        assertThat(doneAt - firstPieceAt).isGreaterThan(TimeUnit.MILLISECONDS.toNanos(300));
    }

    @Test
    void clientLeavingStopsTheProviderAndSettlesWhatWasSent() throws Exception {
        HttpResponse<Stream<String>> response = stream(LONG_QUESTION);

        // Read three pieces, then close the connection, as a client that gave up would.
        try (Stream<String> body = response.body()) {
            int pieces = 0;
            for (Iterator<String> lines = body.iterator(); lines.hasNext() && pieces < 3; ) {
                if (lines.next().startsWith("data: {")) {
                    pieces++;
                }
            }
        }

        // The server notices the closed connection on its next write, then logs the cancelled request.
        Map<String, Object> row = awaitLogRow("client_disconnected");

        // The answer has about 50 words. Only a few should have been generated before the cancel took effect.
        int completionTokens = ((Number) row.get("completion_tokens")).intValue();
        assertThat(completionTokens).isBetween(1, 20);

        // The money charged for this key must equal the sum of the logged costs, so nothing is double-counted.
        BigDecimal logged = jdbc.queryForList(
                        "SELECT cost_usd FROM request_log WHERE virtual_key = ? AND cost_usd IS NOT NULL",
                        String.class, RESEARCH_KEY)
                .stream()
                .map(BigDecimal::new)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal spent = new BigDecimal(jdbc.queryForObject(
                "SELECT spent_usd FROM usage WHERE virtual_key = ?", String.class, RESEARCH_KEY));
        assertThat(spent).isEqualByComparingTo(logged);
    }

    @Test
    void streamFallsBackToBackupWhenPrimaryFailsBeforeAnyPiece() throws Exception {
        MockProvider primary = (MockProvider) providers.get("alpha");
        primary.setFailing(true);
        try {
            HttpResponse<Stream<String>> response = stream("Hello failover");

            List<String> lines;
            try (Stream<String> body = response.body()) {
                lines = body.filter(line -> !line.isBlank()).toList();
            }

            assertThat(lines.get(lines.size() - 1)).isEqualTo("data: [DONE]");
            assertThat(answerOf(lines)).startsWith("Mock reply from beta");
        } finally {
            primary.setFailing(false);
        }

        // The log records which provider actually answered and that a fallback was needed.
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT resolved_provider, fallback FROM request_log "
                        + "WHERE virtual_key = ? AND status = 'ok' ORDER BY id DESC LIMIT 1",
                RESEARCH_KEY);
        assertThat(row.get("resolved_provider")).isEqualTo("beta/beta-small");
        assertThat(((Number) row.get("fallback")).intValue()).isEqualTo(1);
    }

    // Joins the text of every piece back into the full answer, the way a client would.
    private static String answerOf(List<String> lines) {
        Matcher content = CONTENT.matcher(String.join("\n", lines));
        StringBuilder answer = new StringBuilder();
        while (content.find()) {
            answer.append(content.group(1));
        }
        return answer.toString();
    }

    // Sends a streaming request with the research key, using the fast alias.
    private HttpResponse<Stream<String>> stream(String question) throws Exception {
        String body = """
                {"model": "fast", "stream": true, "messages": [{"role": "user", "content": "%s"}]}
                """.formatted(question);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/chat/completions"))
                .header("Authorization", "Bearer " + RESEARCH_KEY)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofLines());
    }

    // The log row is written just after the server notices the disconnect, so wait for it briefly.
    private Map<String, Object> awaitLogRow(String status) throws InterruptedException {
        for (int attempt = 0; attempt < 50; attempt++) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT completion_tokens FROM request_log WHERE virtual_key = ? AND status = ? "
                            + "ORDER BY id DESC LIMIT 1",
                    RESEARCH_KEY, status);
            if (!rows.isEmpty()) {
                return rows.get(0);
            }
            Thread.sleep(100);
        }
        throw new AssertionError("No request_log row with status " + status);
    }
}
