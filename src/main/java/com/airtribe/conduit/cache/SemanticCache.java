package com.airtribe.conduit.cache;

import com.airtribe.conduit.auth.VirtualKey;
import com.airtribe.conduit.chat.ChatRequest;
import com.airtribe.conduit.store.CacheRepository;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Component;

// Answers a question from an earlier answer when the new question means nearly the same thing.
// Two rules keep answers from leaking: entries are looked up only under the caller's own key,
// and only under the same model name. Each key's threshold decides how close is close enough.
@Component
public class SemanticCache {

    // A saved answer that matched a new question, with the token counts from when it was first answered.
    public record Hit(String response, int promptTokens, int completionTokens) {
    }

    private final Embedder embedder;
    private final CacheRepository entries;

    public SemanticCache(Embedder embedder, CacheRepository entries) {
        this.embedder = embedder;
        this.entries = entries;
    }

    // Returns the best saved answer if it is similar enough. Returns nothing when the cache is off for this key.
    public Optional<Hit> find(VirtualKey key, ChatRequest request) {
        if (!enabled(key)) {
            return Optional.empty();
        }
        float[] question = embedder.embed(questionOf(request));

        CacheRepository.Entry best = null;
        double bestScore = -1;
        for (CacheRepository.Entry entry : entries.entriesFor(key.virtualKey(), request.model())) {
            double score = Embedder.cosine(question, entry.promptEmbedding());
            if (score > bestScore) {
                bestScore = score;
                best = entry;
            }
        }

        if (best == null || bestScore < key.semanticCache().similarityThreshold()) {
            return Optional.empty();
        }
        entries.recordHit(best.id());
        return Optional.of(new Hit(best.response(), best.promptTokens(), best.completionTokens()));
    }

    // Saves an answer so a similar question later can reuse it. Does nothing when the cache is off for this key.
    public void store(VirtualKey key, ChatRequest request, String answer, int promptTokens, int completionTokens) {
        if (!enabled(key)) {
            return;
        }
        entries.insert(key.virtualKey(), request.model(), embedder.embed(questionOf(request)), answer,
                promptTokens, completionTokens, Instant.now());
    }

    public static boolean enabled(VirtualKey key) {
        return key.semanticCache() != null && key.semanticCache().enabled();
    }

    // The question is the last message in the conversation, which is what the client just asked.
    private static String questionOf(ChatRequest request) {
        return request.messages().get(request.messages().size() - 1).content();
    }
}
