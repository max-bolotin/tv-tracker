package com.tvtracker.match;

import java.time.Instant;

public record MatchCacheEntry(
        String key,
        String userId,
        String showId,
        String profileHash,
        MatchScoreResult result,
        Instant expiresAt,
        MatchAnalysis analysis
) {
    public MatchCacheEntry(String key, String userId, String showId, String profileHash,
                           MatchScoreResult result, Instant expiresAt) {
        this(key, userId, showId, profileHash, result, expiresAt, null);
    }
}
