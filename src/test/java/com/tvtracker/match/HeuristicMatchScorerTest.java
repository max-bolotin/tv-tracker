package com.tvtracker.match;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class HeuristicMatchScorerTest {
    @Test
    void sparseProfileReturnsInsufficientData() {
        HeuristicMatchScorer scorer = new HeuristicMatchScorer(10);
        TasteProfile profile = new TasteProfile(3, 7.5, Map.of(), Map.of(), Map.of(),
                Map.of(), Map.of());

        HeuristicScoreResult result = scorer.score(profile,
                new MatchCandidate(1, "tv", "Candidate", 2024,
                        null, null, null, null, null, null, 8.0));

        assertThat(result.insufficientData()).isTrue();
        assertThat(result.ratingCount()).isEqualTo(3);
        assertThat(result.minRatings()).isEqualTo(10);
    }

    @Test
    void scoreIsClampedAndUsesStoredCastAffinity() {
        HeuristicMatchScorer scorer = new HeuristicMatchScorer(1);
        TasteProfile profile = new TasteProfile(5, 8.0, Map.of(), Map.of(), Map.of(),
                Map.of("bryan cranston", 2.5), Map.of());

        HeuristicScoreResult result = scorer.score(profile,
                new MatchCandidate(1, "tv", "Candidate", 2024,
                        null, null, null, java.util.List.of("Bryan Cranston"),
                        null, null, 9.0));

        assertThat(result.percent()).isBetween(5, 95);
        assertThat(result.reason()).contains("Bryan Cranston");
    }

    @Test
    void appliesCappedGenreAffinityToCandidateScore() {
        HeuristicMatchScorer scorer = new HeuristicMatchScorer(1);
        TasteProfile profile = new TasteProfile(1, 5.0, Map.of("science fiction", 10.0),
                Map.of(), Map.of(), Map.of(), Map.of());

        HeuristicScoreResult result = scorer.score(profile,
                new MatchCandidate(1, "tv", "Candidate", 2024,
                        java.util.List.of("Science Fiction"), null, null, null, null, null, null));

        assertThat(result.percent()).isEqualTo(62);
        assertThat(result.reason()).contains("Science Fiction");
    }
}
