package com.airtribe.conduit.budget;

import com.airtribe.conduit.store.UsageRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

// Keeps each virtual key within its monthly budget.
//
// Spending is saved in the database, so it survives a restart. Money held for requests in progress
// is kept in memory, because those holds last only for the length of one call.
//
// A request follows three steps:
//   1. reserve: hold the worst-case cost, if it fits in the remaining budget
//   2. the provider call runs
//   3. settle: replace the hold with the real cost (or release it if the call failed)
// Each key's steps run under that key's lock, so two requests arriving together cannot both
// spend the last dollars.
@Component
public class BudgetLedger {

    // A held amount. It remembers its key and month, so a hold from one month cannot leak into the next.
    public record Reservation(BudgetLedger.Account account, YearMonth month, BigDecimal amount) {
    }

    private final UsageRepository usage;
    private final Clock clock;
    private final ConcurrentHashMap<String, Account> accounts = new ConcurrentHashMap<>();

    @Autowired
    public BudgetLedger(UsageRepository usage) {
        this(usage, Clock.systemUTC());
    }

    // The clock is passed in so tests can control which month it is.
    BudgetLedger(UsageRepository usage, Clock clock) {
        this.usage = usage;
        this.clock = clock;
    }

    // Tries to hold the estimated cost. Returns empty if it would take the key over its budget.
    public Optional<Reservation> reserve(String virtualKey, BigDecimal monthlyBudget, BigDecimal estimate) {
        return accounts.computeIfAbsent(virtualKey, Account::new)
                .reserve(currentMonth(), monthlyBudget, estimate);
    }

    // Saves the real cost and tokens, and frees the hold.
    public void settle(Reservation reservation, BigDecimal actualCost, int promptTokens, int completionTokens) {
        reservation.account().settle(reservation, actualCost, promptTokens, completionTokens);
    }

    // Frees the hold for a request that failed, so the money is available again.
    public void release(Reservation reservation) {
        reservation.account().release(reservation);
    }

    // Total spent this month by one key, read from the database.
    public BigDecimal spent(String virtualKey) {
        return usage.find(virtualKey, currentMonth())
                .map(UsageRepository.Usage::spent)
                .orElse(BigDecimal.ZERO);
    }

    private YearMonth currentMonth() {
        return YearMonth.now(clock);
    }

    // The state for one key. Its methods are synchronized, so one key's steps never interleave.
    final class Account {

        private final String virtualKey;
        private YearMonth heldMonth;
        private BigDecimal held = BigDecimal.ZERO;

        Account(String virtualKey) {
            this.virtualKey = virtualKey;
        }

        synchronized Optional<Reservation> reserve(YearMonth now, BigDecimal monthlyBudget, BigDecimal estimate) {
            startNewMonthIfNeeded(now);

            // Money already saved as spent, plus money held for other requests in progress, plus this estimate.
            BigDecimal spent = usage.find(virtualKey, now)
                    .map(UsageRepository.Usage::spent)
                    .orElse(BigDecimal.ZERO);
            if (spent.add(held).add(estimate).compareTo(monthlyBudget) > 0) {
                return Optional.empty();
            }

            held = held.add(estimate);
            return Optional.of(new Reservation(this, now, estimate));
        }

        synchronized void settle(Reservation reservation, BigDecimal actualCost, int promptTokens, int completionTokens) {
            if (reservation.month().equals(heldMonth)) {
                held = held.subtract(reservation.amount());
            }
            usage.add(virtualKey, reservation.month(), actualCost, promptTokens, completionTokens);
        }

        synchronized void release(Reservation reservation) {
            if (reservation.month().equals(heldMonth)) {
                held = held.subtract(reservation.amount());
            }
        }

        // Holds belong to one month. When the month changes, the old holds are no longer relevant.
        private void startNewMonthIfNeeded(YearMonth now) {
            if (!now.equals(heldMonth)) {
                heldMonth = now;
                held = BigDecimal.ZERO;
            }
        }
    }
}
