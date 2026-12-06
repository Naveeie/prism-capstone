package com.airtribe.conduit.ratelimit;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

// A token bucket per virtual key, kept in memory.
//
// Picture a bucket that holds up to requestsPerMinute tokens. Each request takes one token.
// Tokens drip back in at a steady rate, so the bucket is full again after one minute.
// A key that stays quiet builds up a full bucket, so a short burst is allowed.
// A key that sends too fast runs out of tokens and gets refused until more drip in.
@Component
public class InMemoryRateLimiter implements RateLimiter {

    private static final double MILLIS_PER_MINUTE = 60_000.0;

    // One bucket per key. ConcurrentHashMap is safe to use from many threads at once.
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    // The clock in milliseconds. Tests pass in their own clock so they can control time.
    private final LongSupplier clock;

    public InMemoryRateLimiter() {
        this(System::currentTimeMillis);
    }

    InMemoryRateLimiter(LongSupplier clock) {
        this.clock = clock;
    }

    @Override
    public boolean tryAcquire(String virtualKey, int requestsPerMinute) {
        long now = clock.getAsLong();
        // computeIfAbsent creates the bucket the first time a key is seen, and returns the existing one after that.
        Bucket bucket = buckets.computeIfAbsent(virtualKey, k -> new Bucket(requestsPerMinute, now));
        return bucket.tryTake(now);
    }

    // The state of one key's bucket. Its methods are synchronized, so two threads cannot both
    // read the same token count and both take the last token. This is the "no over-admission" guarantee.
    private static final class Bucket {

        private final double capacity;
        private final double tokensPerMillis;
        private double tokens;
        private long lastRefillMillis;

        Bucket(int requestsPerMinute, long now) {
            this.capacity = requestsPerMinute;
            this.tokensPerMillis = requestsPerMinute / MILLIS_PER_MINUTE;
            this.tokens = requestsPerMinute;
            this.lastRefillMillis = now;
        }

        synchronized boolean tryTake(long now) {
            // Add the tokens that dripped in since the last request, but never more than the capacity.
            double refilled = (now - lastRefillMillis) * tokensPerMillis;
            tokens = Math.min(capacity, tokens + refilled);
            lastRefillMillis = now;

            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}
