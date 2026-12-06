package com.airtribe.conduit.chat;

import java.util.List;

// The JSON body Conduit returns for a chat request, in the same shape as OpenAI's response.
// Keeping this shape means existing OpenAI client code works with Conduit unchanged.
public record ChatResponse(
        String id,
        String object,
        long created,
        String model,
        List<Choice> choices,
        Usage usage) {

    // One possible answer. Most requests return a single choice.
    public record Choice(int index, ChatMessage message, String finishReason) {
    }

    // How many tokens were used. A token is a small piece of text, roughly a word or part of one.
    // Conduit uses these counts later to calculate cost.
    public record Usage(int promptTokens, int completionTokens, int totalTokens) {
    }
}
