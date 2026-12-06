package com.airtribe.conduit.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.airtribe.conduit.chat.ChatMessage;
import com.airtribe.conduit.chat.ChatRequest;
import com.airtribe.conduit.chat.ChatResponse;
import com.airtribe.conduit.config.RoutingProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

// Tests the failover logic on its own, without starting the web server.
// Each test builds its own providers, so tests do not affect each other.
class FailoverServiceTest {

    // Short timeout and retry waits keep the tests fast.
    private static final RoutingProperties ROUTING = new RoutingProperties(
            Map.of("fast", List.of("alpha/alpha-small", "beta/beta-small")),
            500,  // timeout in milliseconds
            2,    // retries per provider
            10);  // first retry wait in milliseconds

    private final ChatRequest request =
            new ChatRequest("fast", List.of(new ChatMessage("user", "Hello failover")), false);

    @Test
    void usesPrimaryProviderWhenItIsHealthy() {
        MockProvider primary = new MockProvider("alpha", 0);
        MockProvider backup = new MockProvider("beta", 0);
        FailoverService failover = new FailoverService(ROUTING);

        FailoverService.Result result = failover.complete(targets(primary, backup), request);

        assertThat(result.target().label()).isEqualTo("alpha/alpha-small");
        assertThat(result.fallbackUsed()).isFalse();
    }

    @Test
    void fallsBackToBackupWhenPrimaryIsDown() {
        MockProvider primary = new MockProvider("alpha", 0);
        MockProvider backup = new MockProvider("beta", 0);
        primary.setFailing(true); // simulate an outage of the primary provider
        FailoverService failover = new FailoverService(ROUTING);

        FailoverService.Result result = failover.complete(targets(primary, backup), request);

        assertThat(result.target().label()).isEqualTo("beta/beta-small");
        assertThat(result.fallbackUsed()).isTrue();
        assertThat(result.response().choices().get(0).message().content())
                .contains("beta");
    }

    @Test
    void fallsBackToBackupWhenPrimaryIsTooSlow() {
        // The primary takes 2 seconds, but the timeout is 500 ms, so Conduit should give up on it.
        MockProvider primary = new MockProvider("alpha", 2000);
        MockProvider backup = new MockProvider("beta", 0);
        FailoverService failover = new FailoverService(ROUTING);

        FailoverService.Result result = failover.complete(targets(primary, backup), request);

        assertThat(result.target().label()).isEqualTo("beta/beta-small");
        assertThat(result.fallbackUsed()).isTrue();
    }

    @Test
    void failsClearlyWhenEveryProviderIsDown() {
        MockProvider primary = new MockProvider("alpha", 0);
        MockProvider backup = new MockProvider("beta", 0);
        primary.setFailing(true);
        backup.setFailing(true);
        FailoverService failover = new FailoverService(ROUTING);

        assertThatThrownBy(() -> failover.complete(targets(primary, backup), request))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("All providers failed");
    }

    @Test
    void streamsFromPrimaryWhenHealthy() {
        MockProvider primary = new MockProvider("alpha", 0);
        MockProvider backup = new MockProvider("beta", 0);
        FailoverService failover = new FailoverService(ROUTING);
        List<String> pieces = new ArrayList<>();

        FailoverService.StreamResult result =
                failover.stream(targets(primary, backup), request, pieces::add, new AtomicBoolean(false));

        assertThat(result.target().label()).isEqualTo("alpha/alpha-small");
        assertThat(result.fallbackUsed()).isFalse();
        assertThat(pieces).isNotEmpty();
        assertThat(result.usage().totalTokens()).isPositive();
    }

    @Test
    void streamFallsBackWhenPrimaryFailsBeforeAnyPiece() {
        MockProvider primary = new MockProvider("alpha", 0);
        MockProvider backup = new MockProvider("beta", 0);
        primary.setFailing(true);
        FailoverService failover = new FailoverService(ROUTING);
        List<String> pieces = new ArrayList<>();

        FailoverService.StreamResult result =
                failover.stream(targets(primary, backup), request, pieces::add, new AtomicBoolean(false));

        assertThat(result.target().label()).isEqualTo("beta/beta-small");
        assertThat(result.fallbackUsed()).isTrue();
        assertThat(String.join("", pieces)).contains("beta");
    }

    @Test
    void streamFallsBackWhenPrimaryIsTooSlowToStart() {
        // The timeout applies to the first piece, so a primary that is slow to start is abandoned.
        MockProvider primary = new MockProvider("alpha", 2000);
        MockProvider backup = new MockProvider("beta", 0);
        FailoverService failover = new FailoverService(ROUTING);
        List<String> pieces = new ArrayList<>();

        FailoverService.StreamResult result =
                failover.stream(targets(primary, backup), request, pieces::add, new AtomicBoolean(false));

        assertThat(result.target().label()).isEqualTo("beta/beta-small");
        assertThat(String.join("", pieces)).contains("beta");
    }

    @Test
    void streamNeverSwitchesProvidersAfterAPieceWasSent() {
        // This provider sends one piece and then dies. The backup must not take over the answer.
        ChatProvider dyingMidAnswer = new ChatProvider() {
            @Override
            public String name() {
                return "alpha";
            }

            @Override
            public ChatResponse complete(ChatRequest request) {
                throw new ProviderException("alpha died");
            }

            @Override
            public ChatResponse.Usage stream(ChatRequest request, Consumer<String> onChunk) {
                onChunk.accept("Partial ");
                throw new ProviderException("alpha died mid-answer");
            }
        };
        MockProvider backup = new MockProvider("beta", 0);
        FailoverService failover = new FailoverService(ROUTING);
        List<String> pieces = new ArrayList<>();

        assertThatThrownBy(() -> failover.stream(
                        List.of(new ModelRouter.Target(dyingMidAnswer, "alpha-small"),
                                new ModelRouter.Target(backup, "beta-small")),
                        request, pieces::add, new AtomicBoolean(false)))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("alpha died mid-answer");
        assertThat(pieces).containsExactly("Partial ");
    }

    @Test
    void streamStopsWhenTheClientCancels() {
        MockProvider primary = new MockProvider("alpha", 0);
        MockProvider backup = new MockProvider("beta", 0);
        FailoverService failover = new FailoverService(ROUTING);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        List<String> pieces = new ArrayList<>();

        // The client leaves after the second piece. The next piece should never reach the list.
        assertThatThrownBy(() -> failover.stream(targets(primary, backup), request, piece -> {
                    pieces.add(piece);
                    if (pieces.size() == 2) {
                        cancelled.set(true);
                    }
                }, cancelled))
                .isInstanceOf(ProviderException.class)
                .hasMessageContaining("cancelled");
        assertThat(pieces).hasSize(2);
    }

    // Builds the chain the router would produce, using the given providers and their default models.
    private static List<ModelRouter.Target> targets(MockProvider primary, MockProvider backup) {
        return List.of(
                new ModelRouter.Target(primary, primary.name() + "-small"),
                new ModelRouter.Target(backup, backup.name() + "-small"));
    }
}
