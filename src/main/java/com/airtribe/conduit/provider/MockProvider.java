package com.airtribe.conduit.provider;

import com.airtribe.conduit.chat.ChatMessage;
import com.airtribe.conduit.chat.ChatRequest;
import com.airtribe.conduit.chat.ChatResponse;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

// A fake provider that behaves like a real model without needing a paid API key.
// It can be given a delay to imitate a slow provider, and switched to a failing state
// to imitate an outage. The brief allows mock providers, so this is how we demo and test.
public class MockProvider implements ChatProvider {

    // Pause between words when streaming, so the stream is visible during a demo.
    private static final long MILLIS_BETWEEN_CHUNKS = 20;

    private final String name;
    private final long latencyMillis;

    // AtomicBoolean lets one thread change the flag while other threads read it safely.
    private final AtomicBoolean failing = new AtomicBoolean(false);

    public MockProvider(String name, long latencyMillis) {
        this.name = name;
        this.latencyMillis = latencyMillis;
    }

    @Override
    public String name() {
        return name;
    }

    // Turns the simulated outage on or off, so a demo can take this provider down on purpose.
    public void setFailing(boolean value) {
        failing.set(value);
    }

    public boolean isFailing() {
        return failing.get();
    }

    @Override
    public ChatResponse complete(ChatRequest request) {
        pause(latencyMillis);
        failIfDown();

        String reply = replyFor(request);
        ChatResponse.Usage usage = usageFor(request, reply);

        return new ChatResponse(
                "chatcmpl-" + name + "-" + System.nanoTime(),
                "chat.completion",
                System.currentTimeMillis() / 1000,
                request.model(),
                List.of(new ChatResponse.Choice(0, new ChatMessage("assistant", reply), "stop")),
                usage);
    }

    @Override
    public ChatResponse.Usage stream(ChatRequest request, Consumer<String> onChunk) {
        // The wait before the first piece stands in for the time until the model starts answering.
        pause(latencyMillis);
        failIfDown();

        String reply = replyFor(request);
        // Split into words, keeping the spaces so the pieces join back into the full reply.
        for (String word : reply.split("(?<=\\s)")) {
            onChunk.accept(word);
            pause(MILLIS_BETWEEN_CHUNKS);
        }

        return usageFor(request, reply);
    }

    // The answer this mock gives. It repeats the last message, so tests can check the reply.
    private String replyFor(ChatRequest request) {
        ChatMessage last = request.messages().get(request.messages().size() - 1);
        return "Mock reply from " + name + " to: " + last.content();
    }

    // Fake token counts: one word counts as one token.
    private ChatResponse.Usage usageFor(ChatRequest request, String reply) {
        int promptTokens = countWords(request.messages());
        int completionTokens = countWords(reply);
        return new ChatResponse.Usage(promptTokens, completionTokens, promptTokens + completionTokens);
    }

    private void failIfDown() {
        if (failing.get()) {
            throw new ProviderException(name + " is unavailable");
        }
    }

    // Waits to imitate network and model time.
    private void pause(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            // Restore the interrupt flag so the calling code can see that it was interrupted.
            Thread.currentThread().interrupt();
            throw new ProviderException(name + " was interrupted");
        }
    }

    private int countWords(List<ChatMessage> messages) {
        return messages.stream().mapToInt(m -> countWords(m.content())).sum();
    }

    private int countWords(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return text.trim().split("\\s+").length;
    }
}
