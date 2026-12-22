package com.tvtracker.exception;

import com.tvtracker.match.CandidateUnavailableException;
import com.tvtracker.match.MatchRateLimitException;
import com.tvtracker.exception.FeatureNotAvailableException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerMatchTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void candidateUnavailableUsesServiceUnavailableAndStableErrorCode() {
        var response = handler.handleCandidateUnavailable(
                new CandidateUnavailableException(42, "tv", new IllegalStateException()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).containsEntry("code", "CANDIDATE_UNAVAILABLE");
    }

    @Test
    void cooldownUsesTooManyRequestsAndRetryAfterHeader() {
        var response = handler.handleMatchCooldown(new MatchRateLimitException(17));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("17");
        assertThat(response.getBody()).containsEntry("code", "MATCH_COOLDOWN");
    }

    @Test
    void featureNotAvailableMapsToForbidden() {
        var response = handler.handleFeatureNotAvailable(new FeatureNotAvailableException());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).containsEntry("code", "FEATURE_NOT_AVAILABLE");
    }
}
