package com.tvtracker.match;

public class MatchRateLimitException extends RuntimeException {
    private final long retryAfterSeconds;

    public MatchRateLimitException(long retryAfterSeconds) {
        super("AI match cooldown is active");
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
