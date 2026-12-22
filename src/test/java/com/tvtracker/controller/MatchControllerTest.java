package com.tvtracker.controller;

import com.tvtracker.exception.InvalidMatchRequestException;
import com.tvtracker.match.Feature;
import com.tvtracker.match.FeatureAccessService;
import com.tvtracker.match.MatchService;
import com.tvtracker.model.CurrentUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MatchControllerTest {
    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsNonPositiveTmdbIdsAsBadRequests() {
        MatchController controller = new MatchController(mock(MatchService.class), mock(FeatureAccessService.class));

        assertThatThrownBy(() -> controller.getShowMatch(0, "tv", null))
                .isInstanceOf(InvalidMatchRequestException.class)
                .hasMessageContaining("positive tmdbId");
    }

    @Test
    void cacheMissReturnsNotFound() throws Exception {
        MatchService matchService = mock(MatchService.class);
        FeatureAccessService featureAccess = mock(FeatureAccessService.class);
        when(featureAccess.canUse(any(CurrentUser.class), eq(Feature.AI_MATCH))).thenReturn(true);
        when(matchService.getCached("default", 42, "tv")).thenReturn(Optional.empty());
        MatchController controller = new MatchController(matchService, featureAccess);

        var response = controller.getShowMatch(42, "tv", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(matchService).getCached("default", 42, "tv");
    }
}
