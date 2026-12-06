package com.airtribe.conduit.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.airtribe.conduit.auth.VirtualKey;
import com.airtribe.conduit.chat.ChatMessage;
import com.airtribe.conduit.chat.ChatRequest;
import com.airtribe.conduit.store.CacheRepository;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

// Tests the semantic cache against a real SQLite file in a temporary folder.
class SemanticCacheTest {

    @TempDir
    Path folder;

    private SemanticCache cache;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:sqlite:" + folder.resolve("test.db"));
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        cache = new SemanticCache(new MockEmbedder(), new CacheRepository(new JdbcTemplate(dataSource)));
    }

    @Test
    void aRewordedQuestionGetsTheSavedAnswer() {
        VirtualKey team = key("team-a", 0.85);
        cache.store(team, question("fast", "What is a message queue?"), "A message queue passes messages.", 6, 5);

        var hit = cache.find(team, question("fast", "Can you tell me about message queues?"));

        assertThat(hit).isPresent();
        assertThat(hit.get().response()).isEqualTo("A message queue passes messages.");
    }

    @Test
    void anUnrelatedQuestionGetsNoAnswer() {
        VirtualKey team = key("team-a", 0.85);
        cache.store(team, question("fast", "What is a message queue?"), "A message queue passes messages.", 6, 5);

        assertThat(cache.find(team, question("fast", "How do I bake sourdough bread?"))).isEmpty();
    }

    @Test
    void theSameQuestionFromAnotherKeyGetsNoAnswer() {
        // Tenants must never see each other's answers, even for the identical question.
        cache.store(key("team-a", 0.85), question("fast", "What is a message queue?"), "Team A's answer.", 6, 5);

        assertThat(cache.find(key("team-b", 0.85), question("fast", "What is a message queue?"))).isEmpty();
    }

    @Test
    void theSameQuestionUnderAnotherModelNameGetsNoAnswer() {
        VirtualKey team = key("team-a", 0.85);
        cache.store(team, question("fast", "What is a message queue?"), "A message queue passes messages.", 6, 5);

        assertThat(cache.find(team, question("smart", "What is a message queue?"))).isEmpty();
    }

    @Test
    void nothingIsSavedOrFoundWhenTheCacheIsOffForTheKey() {
        VirtualKey off = new VirtualKey("team-off", "off", new BigDecimal("5"),
                new VirtualKey.RateLimit(10, null), List.of("fast"),
                new VirtualKey.SemanticCache(false, null));

        cache.store(off, question("fast", "What is a message queue?"), "A message queue passes messages.", 6, 5);

        assertThat(cache.find(off, question("fast", "What is a message queue?"))).isEmpty();
    }

    private static VirtualKey key(String name, double threshold) {
        return new VirtualKey(name, name, new BigDecimal("50"),
                new VirtualKey.RateLimit(60, null), List.of("fast", "smart"),
                new VirtualKey.SemanticCache(true, threshold));
    }

    private static ChatRequest question(String model, String text) {
        return new ChatRequest(model, List.of(new ChatMessage("user", text)), false);
    }
}
