package com.airtribe.conduit.routing;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

// Scores the difficulty classifier against a length-only baseline, as the roadmap requires.
// The course set (routing_eval.jsonl) was read before the rules were written, so it may flatter the classifier.
// The held-out set (routing_heldout.jsonl) was written after the rules and never used to tune them.
// Each set prints every case and the totals. The classifier must beat the baseline on both sets.
class RoutingEvalTest {

    // The baseline: any prompt longer than this many words is "smart", everything else is "fast".
    private static final int BASELINE_MAX_WORDS = 30;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final DifficultyClassifier classifier = new DifficultyClassifier();

    // One labelled prompt, read from a line of a .jsonl file.
    private record Case(String id, String expectedTier, String prompt) {
    }

    @Test
    void classifierBeatsLengthBaselineOnTheCourseCases() throws IOException {
        assertClassifierBeatsBaseline("course cases", load("data/routing_eval.jsonl"));
    }

    @Test
    void classifierBeatsLengthBaselineOnTheHeldOutCases() throws IOException {
        assertClassifierBeatsBaseline("held-out cases", load("data/routing_heldout.jsonl"));
    }

    private void assertClassifierBeatsBaseline(String setName, List<Case> cases) {
        int classifierRight = 0;
        int baselineRight = 0;
        System.out.println("\nRouting eval: " + setName);
        for (Case c : cases) {
            String predicted = classifier.classify(c.prompt()).tier();
            String baseline = lengthBaseline(c.prompt());
            if (predicted.equals(c.expectedTier())) {
                classifierRight++;
            }
            if (baseline.equals(c.expectedTier())) {
                baselineRight++;
            }
            System.out.printf("  %-9s expected=%-5s classifier=%-5s baseline=%-5s %s%n",
                    c.id(), c.expectedTier(), predicted, baseline,
                    predicted.equals(c.expectedTier()) ? "" : "<- classifier miss");
        }
        System.out.printf("  classifier %d/%d (%.0f%%), length baseline %d/%d (%.0f%%)%n",
                classifierRight, cases.size(), 100.0 * classifierRight / cases.size(),
                baselineRight, cases.size(), 100.0 * baselineRight / cases.size());

        assertThat(classifierRight).isGreaterThan(baselineRight);
    }

    private static String lengthBaseline(String prompt) {
        int words = prompt.trim().split("\\s+").length;
        return words > BASELINE_MAX_WORDS ? "smart" : "fast";
    }

    private static List<Case> load(String path) throws IOException {
        return Files.readAllLines(Path.of(path)).stream()
                .filter(line -> !line.isBlank())
                .map(RoutingEvalTest::parse)
                .toList();
    }

    private static Case parse(String line) {
        try {
            JsonNode node = JSON.readTree(line);
            return new Case(node.get("id").asText(), node.get("expected_tier").asText(), node.get("prompt").asText());
        } catch (IOException e) {
            throw new IllegalStateException("Bad line in routing eval file: " + line, e);
        }
    }
}
