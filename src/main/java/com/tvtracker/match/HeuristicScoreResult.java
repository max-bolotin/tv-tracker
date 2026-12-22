package com.tvtracker.match;

public record HeuristicScoreResult(
        Integer percent,
        String confidence,
        String reason,
        int ratingCount,
        int minRatings
) {
    public boolean insufficientData() {
        return percent == null;
    }

    public static HeuristicScoreResult insufficient(int ratingCount, int minRatings) {
        return new HeuristicScoreResult(null, "low",
                "Rate a few more shows to unlock this.", ratingCount, minRatings);
    }
}
