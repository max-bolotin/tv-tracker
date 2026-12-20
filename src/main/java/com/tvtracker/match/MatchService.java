package com.tvtracker.match;

import com.tvtracker.model.Actor;
import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.provider.MetadataService;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MatchService {
    private final JsonStorageService showStorage;
    private final MovieStorageService movieStorage;
    private final MetadataService metadata;
    private final TasteProfileService tasteProfileService;
    private final HeuristicMatchScorer heuristicScorer;
    private final MatchProviderChain providerChain;
    private final MatchScoreStorage cache;
    private final Clock clock;
    private final Duration cacheTtl;
    private final Duration cooldown;
    private final int llmDailyLimit;
    private final double heuristicWeight;
    private final double llmWeight;
    private final Map<String, Integer> dailyCalls = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastPost = new ConcurrentHashMap<>();
    private volatile LocalDate callDate;

    public MatchService(JsonStorageService showStorage,
                        MovieStorageService movieStorage,
                        MetadataService metadata,
                        TasteProfileService tasteProfileService,
                        HeuristicMatchScorer heuristicScorer,
                        MatchProviderChain providerChain,
                        MatchScoreStorage cache,
                        Clock clock,
                        @Value("${features.ai-match.cache-ttl:P30D}") Duration cacheTtl,
                        @Value("${features.ai-match.cooldown:PT5S}") Duration cooldown,
                        @Value("${features.ai-match.llm-daily-limit:10}") int llmDailyLimit,
                        @Value("${features.ai-match.heuristic-weight:0.6}") double heuristicWeight,
                        @Value("${features.ai-match.llm-weight:0.4}") double llmWeight) {
        this.showStorage = showStorage;
        this.movieStorage = movieStorage;
        this.metadata = metadata;
        this.tasteProfileService = tasteProfileService;
        this.heuristicScorer = heuristicScorer;
        this.providerChain = providerChain;
        this.cache = cache;
        this.clock = clock;
        this.cacheTtl = cacheTtl;
        this.cooldown = cooldown;
        this.llmDailyLimit = llmDailyLimit;
        this.heuristicWeight = heuristicWeight;
        this.llmWeight = llmWeight;
        this.callDate = LocalDate.now(clock);
    }

    public Optional<MatchScoreResult> getCached(String userId, long tmdbId, String mediaType) throws IOException {
        TasteProfile profile = loadProfile(userId);
        String profileHash = tasteProfileService.profileHash(profile);
        String key = key(userId, mediaType, tmdbId, profileHash);
        return cache.find(key, cacheTtl).map(entry -> withCached(entry.result(), true));
    }

    public MatchScoreResult compute(String userId, long tmdbId, String mediaType, boolean refresh)
            throws IOException {
        if (tmdbId <= 0) throw new IllegalArgumentException("A positive tmdbId is required");
        String normalizedMediaType = "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
        TasteProfile profile = loadProfile(userId);
        String profileHash = tasteProfileService.profileHash(profile);
        String key = key(userId, normalizedMediaType, tmdbId, profileHash);
        if (!refresh) {
            Optional<MatchCacheEntry> cached = cache.find(key, cacheTtl);
            if (cached.isPresent()) return withCached(cached.get().result(), true);
        }

        Instant now = clock.instant();
        String postKey = userId + ":" + normalizedMediaType + ":" + tmdbId;
        Instant last = lastPost.get(postKey);
        if (!refresh && last != null && last.plus(cooldown).isAfter(now)) {
            Optional<MatchCacheEntry> existing = cache.find(key, cacheTtl);
            if (existing.isPresent()) return withCached(existing.get().result(), true);
        }
        lastPost.put(postKey, now);

        MatchCandidate candidate = loadCandidate(normalizedMediaType, tmdbId);
        HeuristicScoreResult heuristic = heuristicScorer.score(profile, candidate);
        if (heuristic.insufficientData()) {
            MatchScoreResult insufficient = new MatchScoreResult(50, "UNSURE", "low",
                    heuristic.reason(), "HEURISTIC", null, false, now,
                    heuristic.ratingCount(), heuristic.minRatings());
            cache.put(new MatchCacheEntry(key, userId, normalizedMediaType + ":" + tmdbId,
                    profileHash, insufficient, now.plus(cacheTtl)));
            return insufficient;
        }

        MatchScoreResult result;
        if (!llmCallAllowed(userId, now)) {
            result = heuristicResult(heuristic, null, false, now);
        } else {
            Optional<MatchScoreProvider.LlmMatchResult> llm = providerChain.score(profile, candidate);
            if (llm.isPresent()) {
                MatchScoreProvider.LlmMatchResult response = llm.get();
                int percent = clamp((int) Math.round(
                        heuristic.percent() * heuristicWeight + response.percent() * llmWeight));
                String reason = trimReason(response.reason());
                result = new MatchScoreResult(percent, MatchScoreResult.verdictFor(percent),
                        response.confidence(), reason, "LLM", response.provider(), false, now);
            } else {
                result = heuristicResult(heuristic, null, false, now);
            }
        }
        cache.put(new MatchCacheEntry(key, userId, normalizedMediaType + ":" + tmdbId,
                profileHash, result, now.plus(cacheTtl)));
        return result;
    }

    public void checkCooldown(String userId, long tmdbId, String mediaType) throws IOException {
        // Cooldown is applied in compute; retained as a separate hook for controller tests.
    }

    private synchronized boolean llmCallAllowed(String userId, Instant now) {
        LocalDate date = LocalDate.now(clock);
        if (!date.equals(callDate)) {
            callDate = date;
            dailyCalls.clear();
        }
        int calls = dailyCalls.getOrDefault(userId, 0);
        if (calls >= llmDailyLimit) return false;
        dailyCalls.put(userId, calls + 1);
        return true;
    }

    private TasteProfile loadProfile(String userId) throws IOException {
        return tasteProfileService.build(showStorage.loadAll(userId), movieStorage.load(userId));
    }

    private MatchCandidate loadCandidate(String mediaType, long tmdbId) {
        try {
            if ("movie".equals(mediaType)) {
                MovieEntry movie = metadata.fetchMovieDetails(tmdbId, false).movie();
                return new MatchCandidate(tmdbId, "movie", movie.title,
                        year(movie.releaseDate), movie.matchGenres, List.of(), List.of(),
                        actorNames(movie.cast), List.of(), movie.overview,
                        parseImdb(movie.imdbRating));
            }
            TrackedShow show = metadata.fetchDetails(tmdbId, null, false);
            return new MatchCandidate(tmdbId, "tv", show.title,
                    show.firstAirYear, show.matchGenres, List.of(), show.matchCreators,
                    actorNames(show.cast), show.matchNetworks, show.overview,
                    parseImdb(show.imdbRating));
        } catch (Exception e) {
            return new MatchCandidate(tmdbId, mediaType, "Unknown title",
                    null, List.of(), List.of(), List.of(), List.of(), List.of(), null, null);
        }
    }

    private MatchScoreResult heuristicResult(HeuristicScoreResult heuristic, String provider,
                                             boolean cached, Instant now) {
        int percent = heuristic.percent();
        return new MatchScoreResult(percent, MatchScoreResult.verdictFor(percent),
                heuristic.confidence(), heuristic.reason(), "HEURISTIC", provider, cached, now);
    }

    private MatchScoreResult withCached(MatchScoreResult result, boolean cached) {
        return new MatchScoreResult(result.percent(), result.verdict(), result.confidence(),
                result.reason(), result.source(), result.provider(), cached, result.computedAt(),
                result.ratingCount(), result.requiredRatings());
    }

    private static String key(String userId, String mediaType, long tmdbId, String profileHash) {
        return userId + "|" + mediaType + "|" + tmdbId + "|" + profileHash;
    }

    private static int clamp(int value) {
        return Math.max(5, Math.min(97, value));
    }

    private static Integer year(String date) {
        if (date == null || date.length() < 4) return null;
        try { return Integer.parseInt(date.substring(0, 4)); } catch (Exception e) { return null; }
    }

    private static Double parseImdb(String value) {
        if (value == null) return null;
        try { return Double.parseDouble(value); } catch (Exception e) { return null; }
    }

    private static List<String> actorNames(List<Actor> cast) {
        if (cast == null) return List.of();
        return cast.stream().filter(actor -> actor != null && actor.name != null)
                .map(actor -> actor.name).limit(5).toList();
    }

    private static String trimReason(String reason) {
        if (reason == null) return "This match reflects your rating pattern.";
        String[] words = reason.trim().split("\\s+");
        if (words.length <= 45) return reason.trim();
        return String.join(" ", java.util.Arrays.copyOf(words, 45)).trim();
    }
}
