package com.airtribe.conduit.chat;

import java.util.List;

// One streamed piece of an answer, shaped like OpenAI's chat.completion.chunk.
// Clients join the pieces together to rebuild the full answer.
public record ChatChunk(String id, String object, long created, String model, List<Choice> choices) {

    public record Choice(int index, Delta delta, String finishReason) {
    }

    // The new text in this piece.
    public record Delta(String content) {
    }

    // Builds a chunk that carries one piece of text.
    public static ChatChunk piece(String id, String model, String content) {
        return new ChatChunk(id, "chat.completion.chunk", System.currentTimeMillis() / 1000, model,
                List.of(new Choice(0, new Delta(content), null)));
    }
}
