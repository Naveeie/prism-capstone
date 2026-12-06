package com.airtribe.conduit.routing;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

// Decides whether a prompt needs the strong model ("smart") or the cheap one ("fast").
// It is rule-based: it looks for words that usually mean a task needs careful reasoning, such as "prove",
// "design", or "trade-off". Prompt length is not used, because a long prompt can ask for something trivial.
// Each rule is a word or word stem. \b marks the start of a word, so "plan" does not match "explain".
@Component
public class DifficultyClassifier {

    // The result of one decision: the tier to use, and a short reason that goes into the request log.
    public record Decision(String tier, String reason) {
    }

    private static final List<String> HARD_TASK_WORDS = List.of(
            // proofs and maths
            "prove", "proof", "disprove", "theorem", "derive", "O\\(",
            // design and judgement
            "design", "architect", "trade-?offs?", "compare", "comparison", "recommend", "justif", "plan\\b",
            // debugging and performance
            "debug", "root cause", "p9[59]", "bottleneck",
            // algorithms and complexity
            "algorithm", "complexity", "optimi[sz]e",
            // distributed systems and concurrency
            "distributed", "consisten", "partition", "quorum", "concurren", "deadlock", "race condition",
            // migrations and rollouts
            "migrat", "rollback", "roll back", "rollout",
            // multi-step reasoning
            "estimat", "analy[sz]e", "step by step", "reasoning");

    private static final Pattern HARD_TASK = Pattern.compile(
            "\\b(?:" + String.join("|", HARD_TASK_WORDS) + ")", Pattern.CASE_INSENSITIVE);

    public Decision classify(String prompt) {
        Matcher match = HARD_TASK.matcher(prompt == null ? "" : prompt);
        if (match.find()) {
            return new Decision("smart", "smart: matched \"" + match.group() + "\"");
        }
        return new Decision("fast", "fast: no hard-task word found");
    }
}
