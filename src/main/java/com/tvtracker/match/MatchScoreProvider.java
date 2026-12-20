package com.tvtracker.match;

import java.util.Optional;

public interface MatchScoreProvider {
    String name();
    Optional<LlmMatchResult> score(TasteProfile profile, MatchCandidate candidate);

    record LlmMatchResult(int percent, String confidence, String reason, String provider) {}
}
