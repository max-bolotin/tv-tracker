package com.tvtracker.match;

import java.util.List;

public record MatchAnalysis(
        List<DriverEvidence> positiveDrivers,
        List<DriverEvidence> negativeDrivers,
        List<LowRatedCause> lowRatedCauses,
        CandidateHits candidateHits,
        Integer baseRate,
        String counterArgument
) {
    public MatchAnalysis {
        positiveDrivers = positiveDrivers == null ? List.of() : List.copyOf(positiveDrivers);
        negativeDrivers = negativeDrivers == null ? List.of() : List.copyOf(negativeDrivers);
        lowRatedCauses = lowRatedCauses == null ? List.of() : List.copyOf(lowRatedCauses);
        candidateHits = candidateHits == null ? CandidateHits.empty() : candidateHits;
    }

    public record DriverEvidence(String driver, List<String> evidence) {
        public DriverEvidence {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }

    public record LowRatedCause(String title, String cause, String confidence) {}

    public record TraitHit(String trait, String driver) {}

    public record CandidateHits(List<TraitHit> positive, List<TraitHit> negative, List<String> neutral) {
        public CandidateHits {
            positive = positive == null ? List.of() : List.copyOf(positive);
            negative = negative == null ? List.of() : List.copyOf(negative);
            neutral = neutral == null ? List.of() : List.copyOf(neutral);
        }

        public static CandidateHits empty() {
            return new CandidateHits(List.of(), List.of(), List.of());
        }
    }
}
