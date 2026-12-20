package com.tvtracker.match;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Locale;

@Service
public class HeuristicMatchScorer {
    private final int minRatings;

    @Autowired
    public HeuristicMatchScorer(@Value("${features.ai-match.min-ratings:10}") int minRatings) {
        this.minRatings = minRatings;
    }

    public HeuristicMatchScorer() {
        this(10);
    }

    public HeuristicScoreResult score(TasteProfile profile, MatchCandidate candidate) {
        if (profile == null || profile.ratingCount() < minRatings) {
            return HeuristicScoreResult.insufficient(profile == null ? 0 : profile.ratingCount(), minRatings);
        }

        double estimate = 50 + (profile.meanRating() - 5.0) * 3.0;
        double affinity = 0;
        int signals = 0;
        String strongest = null;
        double strongestValue = 0;

        if (candidate != null) {
            for (String castName : candidate.cast()) {
                String name = castName.toLowerCase(Locale.ROOT);
                Double value = profile.castAffinity().get(name);
                if (value != null) {
                    affinity += value;
                    signals++;
                    if (Math.abs(value) > Math.abs(strongestValue)) {
                        strongest = castName;
                        strongestValue = value;
                    }
                }
            }
            if (candidate.year() != null) {
                String decade = (candidate.year() / 10 * 10) + "s";
                Double value = profile.networkAffinity().get(decade);
                if (value != null) {
                    affinity += value * 0.5;
                    signals++;
                }
            }
        }
        if (signals > 0) estimate += Math.max(-18, Math.min(18, affinity / signals * 4));
        if (candidate != null && candidate.imdbRating() != null) {
            estimate += (candidate.imdbRating() - 7.0) * 1.5;
        }

        int percent = Math.max(5, Math.min(95, (int) Math.round(estimate)));
        String reason = strongest == null
                ? "Your ratings and the show’s stored IMDb signal suggest a similar match."
                : "You tend to rate shows featuring " + strongest + " highly, and this title fits that pattern.";
        if (reason.length() > 100) reason = reason.substring(0, 100);
        return new HeuristicScoreResult(percent, percent >= 75 ? "high" : percent >= 55 ? "medium" : "low",
                reason, profile.ratingCount(), minRatings);
    }
}
