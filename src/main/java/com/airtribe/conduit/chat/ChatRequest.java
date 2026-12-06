package com.airtribe.conduit.chat;

import java.util.List;

// The JSON body a client sends to POST /v1/chat/completions.
// Example:
// {
//   "model": "fast",
//   "messages": [{"role": "user", "content": "Hello"}],
//   "stream": false,
//   "max_tokens": 100
// }
// model is an alias such as "fast" or "smart" that Conduit resolves to a real model.
// stream = true means the answer should arrive piece by piece instead of all at once.
// maxTokens is the longest answer the client accepts. It may be null, in which case Conduit uses a default.
public record ChatRequest(String model, List<ChatMessage> messages, boolean stream, Integer maxTokens) {

    // Convenience for code that does not set a maximum output length.
    public ChatRequest(String model, List<ChatMessage> messages, boolean stream) {
        this(model, messages, stream, null);
    }

    // A copy of this request for a different model name, used once a provider has been chosen.
    public ChatRequest withModel(String newModel) {
        return new ChatRequest(newModel, messages, stream, maxTokens);
    }

    // A rough size of the prompt, counted in words, used to estimate cost before the call.
    // Real tokenizers count differently, so this is an estimate that is kept on the safe side.
    public int estimatedPromptTokens() {
        return messages.stream().mapToInt(m -> wordCount(m.content())).sum();
    }

    private static int wordCount(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return text.trim().split("\\s+").length;
    }
}
