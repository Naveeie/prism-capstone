package com.airtribe.conduit.budget;

import static org.assertj.core.api.Assertions.assertThat;

import com.airtribe.conduit.store.UsageRepository;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

// Tests the budget ledger against a real SQLite file in a temporary folder.
// The clock is fixed, so every test runs in the same month.
class BudgetLedgerTest {

    private static final BigDecimal TEN_DOLLARS = new BigDecimal("10");

    @TempDir
    Path folder;

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), ZoneOffset.UTC);

    private JdbcTemplate jdbc;
    private BudgetLedger ledger;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:sqlite:" + folder.resolve("test.db"));
        jdbc = new JdbcTemplate(dataSource);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        ledger = new BudgetLedger(new UsageRepository(jdbc), clock);
    }

    @Test
    void reservesWhenTheEstimateFitsTheBudget() {
        Optional<BudgetLedger.Reservation> reservation =
                ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("4"));

        assertThat(reservation).isPresent();
    }

    @Test
    void refusesWhenTheEstimateWouldExceedTheBudget() {
        assertThat(ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("11"))).isEmpty();
    }

    @Test
    void holdsCountAgainstTheBudgetBeforeTheCallFinishes() {
        // Two requests of $6 each cannot both fit in a $10 budget, even before either one has settled.
        assertThat(ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("6"))).isPresent();
        assertThat(ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("6"))).isEmpty();
    }

    @Test
    void settleSavesTheRealCostAndFreesTheHold() {
        BudgetLedger.Reservation reservation =
                ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("6")).orElseThrow();

        // The request turned out cheaper than the worst case, so the unused $5 becomes available again.
        ledger.settle(reservation, new BigDecimal("1"), 5, 10);

        assertThat(ledger.spent("team-a")).isEqualByComparingTo("1");
        assertThat(ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("9"))).isPresent();
    }

    @Test
    void releaseFreesTheHoldWhenTheCallFails() {
        BudgetLedger.Reservation reservation =
                ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("6")).orElseThrow();

        ledger.release(reservation);

        assertThat(ledger.spent("team-a")).isEqualByComparingTo("0");
        assertThat(ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("10"))).isPresent();
    }

    @Test
    void spendingSurvivesARestart() {
        BudgetLedger.Reservation reservation =
                ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("2")).orElseThrow();
        ledger.settle(reservation, new BigDecimal("2"), 5, 10);

        // A new ledger on the same database file, as after an app restart, still knows the spending.
        BudgetLedger afterRestart = new BudgetLedger(new UsageRepository(jdbc), clock);

        assertThat(afterRestart.spent("team-a")).isEqualByComparingTo("2");
        assertThat(afterRestart.reserve("team-a", TEN_DOLLARS, new BigDecimal("9"))).isEmpty();
    }

    @Test
    void keysHaveSeparateBudgets() {
        assertThat(ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("10"))).isPresent();
        assertThat(ledger.reserve("team-a", TEN_DOLLARS, new BigDecimal("1"))).isEmpty();

        assertThat(ledger.reserve("team-b", TEN_DOLLARS, new BigDecimal("10"))).isPresent();
    }

    @Test
    void neverAllowsMoreThanTheBudgetUnderConcurrentLoad() throws Exception {
        // 50 threads each try to hold $1 against a $10 budget at the same moment.
        int requests = 50;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();

        for (int i = 0; i < requests; i++) {
            results.add(pool.submit(() -> {
                startGate.await();
                return ledger.reserve("team-a", TEN_DOLLARS, BigDecimal.ONE).isPresent();
            }));
        }
        startGate.countDown();

        int admitted = 0;
        for (Future<Boolean> result : results) {
            if (result.get()) {
                admitted++;
            }
        }
        pool.shutdown();

        assertThat(admitted).isEqualTo(10);
    }
}
