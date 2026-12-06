package com.airtribe.conduit.cache;

// Turns a question into a list of numbers (a vector), so that questions with similar meaning
// get vectors pointing in similar directions. The cache compares these vectors to find matches.
public interface Embedder {

    float[] embed(String text);

    // Cosine similarity: 1.0 means the same direction (same meaning), 0 means nothing in common.
    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0 || normB == 0) {
            return 0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
