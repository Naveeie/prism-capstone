package com.airtribe.conduit.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

// Tests the token bucket limiter. The clock is controlled by the test,
// so the tests run instantly and give the same result every time.
class InMemoryRateLimiterTest {

    private final AtomicLong now = new AtomicLong(0);
    private final InMemoryRateLimiter limiter = new InMemoryRateLimiter(now::get);

    @Test
    void admitsUpToTheLimitThenRefuses() {
        assertThat(limiter.tryAcquire("team-a", 3)).isTrue();
        assertThat(limiter.tryAcquire("team-a", 3)).isTrue();
        assertThat(limiter.tryAcquire("team-a", 3)).isTrue();
        assertThat(limiter.tryAcquire("team-a", 3)).isFalse();
    }

    @Test
    void tokensComeBackOverTime() {
        // Empty the bucket of 60 tokens. One minute refills 60 tokens, so 1 second refills 1 token.
        for (int i = 0; i < 60; i++) {
            limiter.tryAcquire("team-a", 60);
        }
        assertThat(limiter.tryAcquire("team-a", 60)).isFalse();

        now.addAndGet(1_000); // wait one second

        assertThat(limiter.tryAcquire("team-a", 60)).isTrue();
        assertThat(limiter.tryAcquire("team-a", 60)).isFalse();
    }

    @Test
    void bucketNeverHoldsMoreThanTheLimit() {
        // Wait far longer than a minute. The bucket fills up to 60 and no more.
        now.addAndGet(10 * 60_000);

        int admitted = 0;
        for (int i = 0; i < 100; i++) {
            if (limiter.tryAcquire("team-a", 60)) {
                admitted++;
            }
        }
        assertThat(admitted).isEqualTo(60);
    }

    @Test
    void keysHaveSeparateBuckets() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("team-a", 3);
        }
        assertThat(limiter.tryAcquire("team-a", 3)).isFalse();

        // team-b has its own bucket, so it is not affected by team-a's traffic.
        assertThat(limiter.tryAcquire("team-b", 3)).isTrue();
    }

    @Test
    void neverAdmitsMoreThanTheLimitUnderConcurrentLoad() throws Exception {
        int limit = 60;
        int requests = 100;

        // Many threads hit the same key at the same moment. The clock is fixed, so no tokens drip in.
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();

        for (int i = 0; i < requests; i++) {
            results.add(pool.submit(() -> {
                startGate.await(); // every thread waits here, then they all go together
                return limiter.tryAcquire("team-a", limit);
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

        assertThat(admitted).isEqualTo(limit);
    }
}
