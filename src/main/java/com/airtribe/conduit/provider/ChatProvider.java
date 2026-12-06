package com.airtribe.conduit.provider;

import com.airtribe.conduit.chat.ChatRequest;
import com.airtribe.conduit.chat.ChatResponse;
import java.util.function.Consumer;

// The contract every model provider must follow.
// An interface only lists what a class must do, not how. This lets Conduit treat a mock provider
// and a real provider the same way, and swap one for the other without changing the rest of the code.
public interface ChatProvider {

    // A short name for this provider, such as "alpha". Conduit shows it to clients in the x-conduit-provider header.
    String name();

    // Sends the request and waits for the whole answer.
    // Throws ProviderException if the provider fails, so the caller can retry or fall back.
    ChatResponse complete(ChatRequest request);

    // Sends the request and passes the answer to onChunk in small pieces, as they are produced.
    // Returns the token usage once the answer is finished.
    // Throws ProviderException if the provider fails. A failure before the first piece lets the caller
    // try another provider. Once pieces have reached the client, switching providers is no longer possible.
    ChatResponse.Usage stream(ChatRequest request, Consumer<String> onChunk);
}
