package com.airtribe.conduit.ratelimit;

// Decides whether one more request may go through for a virtual key.
// Returns true if the request is admitted and counted, false if the key is over its limit.
// This is an interface so the in-memory version can later be replaced by a shared store (such as Redis)
// when Conduit runs as several instances, without changing the code that calls it.
public interface RateLimiter {

    boolean tryAcquire(String virtualKey, int requestsPerMinute);
}
