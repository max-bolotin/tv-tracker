package com.tvtracker.match;

import java.time.Instant;

public record StoredAiProviderSettings(String provider, String model, String encodedApiKey,
                                       Boolean lastTestValid, String lastTestMessage, Instant lastTestedAt) {}
