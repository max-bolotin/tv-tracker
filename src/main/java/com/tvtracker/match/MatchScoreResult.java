package com.tvtracker.match;

import java.time.Instant;

public record MatchScoreResult(
        int percent,
        String verdict,
        String confidence,
        String reason,
        String source,
        String provider,
        boolean cached,
        Instant computedAt,
        Integer ratingCount,
        Integer requiredRatings,
        String providerWarning
) {
    public MatchScoreResult(int percent, String verdict, String confidence, String reason,
                            String source, String provider, boolean cached, Instant computedAt) {
        this(percent, verdict, confidence, reason, source, provider, cached, computedAt, null, null, null);
    }

    public MatchScoreResult(int percent, String verdict, String confidence, String reason,
                            String source, String provider, boolean cached, Instant computedAt,
                            Integer ratingCount, Integer requiredRatings) {
        this(percent, verdict, confidence, reason, source, provider, cached, computedAt,
                ratingCount, requiredRatings, null);
    }

    public static String verdictFor(int percent) {
        if (percent >= 80) return "LIKELY_FAVORITE";
        if (percent >= 60) return "LIKELY_LIKE";
        if (percent >= 40) return "UNSURE";
        return "UNLIKELY";
    }
}
