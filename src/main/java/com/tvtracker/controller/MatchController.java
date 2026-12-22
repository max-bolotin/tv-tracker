package com.tvtracker.controller;

import com.tvtracker.exception.FeatureNotAvailableException;
import com.tvtracker.exception.InvalidMatchRequestException;
import com.tvtracker.match.Feature;
import com.tvtracker.match.FeatureAccessService;
import com.tvtracker.match.MatchService;
import com.tvtracker.match.MatchScoreResult;
import com.tvtracker.match.UserPlan;
import com.tvtracker.model.CurrentUser;
import com.tvtracker.security.CurrentUserContext;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class MatchController {
    private final MatchService matchService;
    private final FeatureAccessService featureAccess;

    public MatchController(MatchService matchService, FeatureAccessService featureAccess) {
        this.matchService = matchService;
        this.featureAccess = featureAccess;
    }

    @GetMapping("/api/shows/{tmdbId}/match")
    public ResponseEntity<MatchScoreResult> getShowMatch(
            @PathVariable long tmdbId,
            @RequestParam(defaultValue = "tv") String mediaType,
            @AuthenticationPrincipal OAuth2User principal) throws Exception {
        return getMatch(tmdbId, mediaType, principal);
    }

    @PostMapping("/api/shows/{tmdbId}/match")
    public ResponseEntity<MatchScoreResult> postShowMatch(
            @PathVariable long tmdbId,
            @RequestParam(defaultValue = "tv") String mediaType,
            @RequestParam(defaultValue = "false") boolean refresh,
            @AuthenticationPrincipal OAuth2User principal) throws Exception {
        return postMatch(tmdbId, mediaType, refresh, principal);
    }

    @GetMapping("/api/movies/{tmdbId}/match")
    public ResponseEntity<MatchScoreResult> getMovieMatch(
            @PathVariable long tmdbId,
            @RequestParam(defaultValue = "movie") String mediaType,
            @AuthenticationPrincipal OAuth2User principal) throws Exception {
        return getMatch(tmdbId, "movie".equalsIgnoreCase(mediaType) ? "movie" : mediaType, principal);
    }

    @PostMapping("/api/movies/{tmdbId}/match")
    public ResponseEntity<MatchScoreResult> postMovieMatch(
            @PathVariable long tmdbId,
            @RequestParam(defaultValue = "movie") String mediaType,
            @RequestParam(defaultValue = "false") boolean refresh,
            @AuthenticationPrincipal OAuth2User principal) throws Exception {
        return postMatch(tmdbId, "movie".equalsIgnoreCase(mediaType) ? "movie" : mediaType, refresh, principal);
    }

    private ResponseEntity<MatchScoreResult> getMatch(long tmdbId, String mediaType,
                                                       OAuth2User principal) throws Exception {
        validateTmdbId(tmdbId);
        CurrentUser user = currentUser(principal);
        requireFeature(user);
        return matchService.getCached(CurrentUserContext.currentUserId(), tmdbId, mediaType)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(404).build());
    }

    private ResponseEntity<MatchScoreResult> postMatch(long tmdbId, String mediaType, boolean refresh,
                                                        OAuth2User principal) throws Exception {
        validateTmdbId(tmdbId);
        CurrentUser user = currentUser(principal);
        requireFeature(user);
        return ResponseEntity.ok(matchService.compute(
                CurrentUserContext.currentUserId(), tmdbId, mediaType, refresh));
    }

    private void requireFeature(CurrentUser user) {
        if (!featureAccess.canUse(user, Feature.AI_MATCH)) throw new FeatureNotAvailableException();
    }

    private static void validateTmdbId(long tmdbId) {
        if (tmdbId <= 0) throw new InvalidMatchRequestException("A positive tmdbId is required");
    }

    private CurrentUser currentUser(OAuth2User principal) {
        if (principal == null) return new CurrentUser(CurrentUserContext.currentUserId(), null, null, null);
        Map<String, Object> attrs = principal.getAttributes();
        String id = String.valueOf(attrs.getOrDefault("sub", principal.getName()));
        String name = attrs.get("name") == null ? null : String.valueOf(attrs.get("name"));
        String email = attrs.get("email") == null ? null : String.valueOf(attrs.get("email"));
        String picture = attrs.get("picture") == null ? null : String.valueOf(attrs.get("picture"));
        UserPlan plan = UserPlan.FREE;
        if (attrs.get("plan") != null) {
            try { plan = UserPlan.valueOf(String.valueOf(attrs.get("plan")).trim().toUpperCase()); }
            catch (Exception ignored) {}
        }
        return new CurrentUser(id, name, email, picture, plan);
    }
}
