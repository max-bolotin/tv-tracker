package com.tvtracker.match;

import java.util.Optional;
import java.time.Instant;

public interface DossierTextProvider {
    String name();

    default int completionTokenBudget(int requested) {
        return requested;
    }

    default boolean available(Instant now) {
        return true;
    }

    default long rateLimitResponseCount() {
        return 0;
    }

    Optional<ProviderTextResponse> generateText(String systemPrompt, String userMessage, int maxCompletionTokens);
}
