package com.airtribe.conduit.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.airtribe.conduit.chat.ChatMessage;
import com.airtribe.conduit.chat.ChatRequest;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

// Checks that streaming produces the same answer as a normal call, just in pieces.
class MockProviderStreamTest {

    private final ChatRequest request =
            new ChatRequest("alpha-small", List.of(new ChatMessage("user", "Hello streaming world")), true);

    @Test
    void piecesJoinBackIntoTheFullAnswer() {
        MockProvider provider = new MockProvider("alpha", 0);
        List<String> pieces = new ArrayList<>();

        provider.stream(request, pieces::add);

        String joined = String.join("", pieces);
        String wholeAnswer = provider.complete(request).choices().get(0).message().content();
        assertThat(joined).isEqualTo(wholeAnswer);
    }

    @Test
    void sendsManyPiecesNotOneBigPiece() {
        MockProvider provider = new MockProvider("alpha", 0);
        List<String> pieces = new ArrayList<>();

        provider.stream(request, pieces::add);

        assertThat(pieces.size()).isGreaterThan(1);
    }

    @Test
    void returnsUsageOnceTheAnswerIsFinished() {
        MockProvider provider = new MockProvider("alpha", 0);

        var usage = provider.stream(request, piece -> { });

        assertThat(usage.promptTokens()).isEqualTo(3);
        assertThat(usage.totalTokens()).isEqualTo(usage.promptTokens() + usage.completionTokens());
    }

    @Test
    void failsBeforeAnyPieceWhenTheProviderIsDown() {
        MockProvider provider = new MockProvider("alpha", 0);
        provider.setFailing(true);
        List<String> pieces = new ArrayList<>();

        assertThatThrownBy(() -> provider.stream(request, pieces::add))
                .isInstanceOf(ProviderException.class);
        assertThat(pieces).isEmpty();
    }

    @Test
    void stopsSendingPiecesWhenTheCallIsCancelled() {
        MockProvider provider = new MockProvider("alpha", 0);
        List<String> pieces = new ArrayList<>();

        try {
            // Interrupting the thread is how a cancelled call is stopped, the same as future.cancel(true).
            assertThatThrownBy(() -> provider.stream(request, piece -> {
                pieces.add(piece);
                if (pieces.size() == 2) {
                    Thread.currentThread().interrupt();
                }
            })).isInstanceOf(ProviderException.class);
            assertThat(pieces).hasSize(2);
        } finally {
            // Clear the flag so the interrupt does not leak into other tests on this thread.
            Thread.interrupted();
        }
    }
}
