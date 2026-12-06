package com.airtribe.conduit.cache;

import java.util.Set;
import org.springframework.stereotype.Component;

// A simple stand-in for a real embedding model, so the cache works without an embedding API key.
// It counts the meaningful words in a question and places each word in one of 256 buckets.
// Questions that share words end up pointing in similar directions.
// It only matches shared words, so it misses paraphrases that use different words. A real
// embedding model would catch those. That limit is one reason to swap it later.
@Component
public class MockEmbedder implements Embedder {

    private static final int DIMENSIONS = 256;

    // Words that appear in almost every question and say nothing about its topic.
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "is", "are", "be", "of", "to", "in", "on", "for", "and", "or",
            "it", "what", "how", "does", "do", "you", "me", "my", "i", "can", "that", "this",
            "with", "about", "please", "tell", "explain");

    @Override
    public float[] embed(String text) {
        float[] vector = new float[DIMENSIONS];
        for (String word : text.toLowerCase().split("[^a-z0-9]+")) {
            if (word.isEmpty() || STOP_WORDS.contains(word)) {
                continue;
            }
            vector[Math.floorMod(singular(word).hashCode(), DIMENSIONS)] += 1f;
        }
        return normalize(vector);
    }

    // Treats "queues" and "queue" as the same word, the simplest form of stemming.
    private static String singular(String word) {
        return word.length() > 3 && word.endsWith("s") ? word.substring(0, word.length() - 1) : word;
    }

    // Scales the vector to length 1, so longer questions do not look more similar just for being longer.
    private static float[] normalize(float[] vector) {
        double length = 0;
        for (float value : vector) {
            length += value * value;
        }
        length = Math.sqrt(length);
        if (length == 0) {
            return vector;
        }
        float[] scaled = new float[vector.length];
        for (int i = 0; i < vector.length; i++) {
            scaled[i] = (float) (vector[i] / length);
        }
        return scaled;
    }
}
