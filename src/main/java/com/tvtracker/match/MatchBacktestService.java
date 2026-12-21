package com.tvtracker.match;

import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

@Service
public class MatchBacktestService {
    private final JsonStorageService showStorage;
    private final MovieStorageService movieStorage;
    private final TasteProfileService tasteProfileService;
    private final MatchService matchService;
    private final double likedThreshold;

    public MatchBacktestService(JsonStorageService showStorage, MovieStorageService movieStorage,
                                TasteProfileService tasteProfileService, MatchService matchService,
                                @Value("${features.ai-match.liked-threshold:7.0}") double likedThreshold) {
        this.showStorage = showStorage;
        this.movieStorage = movieStorage;
        this.tasteProfileService = tasteProfileService;
        this.matchService = matchService;
        this.likedThreshold = likedThreshold;
    }

    public BacktestResult run(String userId, int limit, int maxRateLimitResponses) throws IOException {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("A backtest user id is required");
        }
        if (limit < 1) throw new IllegalArgumentException("Backtest limit must be positive");
        if (maxRateLimitResponses < 1) {
            throw new IllegalArgumentException("Maximum rate-limit responses must be positive");
        }

        List<TrackedShow> shows = showStorage.loadForImport(userId);
        List<MovieEntry> movies = movieStorage.load(userId);
        TasteProfile fullProfile = tasteProfileService.build(shows, movies);
        List<TasteProfile.RatedTitle> allCandidates = fullProfile.ratedTitles().stream()
                .filter(title -> title.tmdbId() != null && title.tmdbId() > 0
                        && Double.isFinite(title.rating()))
                .sorted(Comparator.comparing((TasteProfile.RatedTitle title) -> safe(title.title()))
                        .thenComparing(title -> safe(title.mediaType()))
                        .thenComparingLong(TasteProfile.RatedTitle::tmdbId))
                .toList();
        List<TasteProfile.RatedTitle> candidates = new ArrayList<>(allCandidates);
        Collections.shuffle(candidates, new Random(0x51A7E));
        if (candidates.size() > limit) candidates = new ArrayList<>(candidates.subList(0, limit));

        long initialRateLimits = matchService.rateLimitResponseCount();
        boolean abortedForRateLimits = false;
        java.util.ArrayList<Prediction> predictions = new java.util.ArrayList<>();
        for (TasteProfile.RatedTitle ratedTitle : candidates) {
            TasteProfile leaveOneOut = tasteProfileService.build(
                    withoutShow(shows, ratedTitle), withoutMovie(movies, ratedTitle));
            MatchCandidate candidate = candidate(ratedTitle);
            MatchScoreResult result = matchService.predictForBacktest(userId, leaveOneOut, candidate);
            boolean actualLiked = ratedTitle.rating() >= likedThreshold;
            predictions.add(new Prediction(ratedTitle.title(), ratedTitle.mediaType(), ratedTitle.year(),
                    ratedTitle.rating(), actualLiked, result.percent(), result.source()));

            if (matchService.rateLimitResponseCount() - initialRateLimits >= maxRateLimitResponses) {
                abortedForRateLimits = true;
                break;
            }
        }

        predictions.sort(Comparator.comparing((Prediction prediction) -> safe(prediction.title()))
                .thenComparing(prediction -> safe(prediction.mediaType()))
                .thenComparing(prediction -> prediction.year() == null ? 0 : prediction.year()));
        return summarize(predictions, limit, allCandidates.size(), abortedForRateLimits,
                matchService.rateLimitResponseCount() - initialRateLimits);
    }

    private static List<TrackedShow> withoutShow(List<TrackedShow> shows, TasteProfile.RatedTitle candidate) {
        if (shows == null) return List.of();
        if ("movie".equalsIgnoreCase(candidate.mediaType())) return shows;
        return shows.stream().filter(show -> show == null || !sameId(show.tmdbId, candidate.tmdbId())).toList();
    }

    private static List<MovieEntry> withoutMovie(List<MovieEntry> movies, TasteProfile.RatedTitle candidate) {
        if (movies == null) return List.of();
        if (!"movie".equalsIgnoreCase(candidate.mediaType())) return movies;
        return movies.stream().filter(movie -> movie == null || !sameId(movie.tmdbId, candidate.tmdbId())).toList();
    }

    private static boolean sameId(Long left, Long right) {
        return left != null && left.equals(right);
    }

    private static MatchCandidate candidate(TasteProfile.RatedTitle title) {
        Double imdbRating = null;
        if (title.imdbRating() != null) {
            try {
                imdbRating = Double.parseDouble(title.imdbRating());
            } catch (NumberFormatException ignored) {
                // Old stored ratings may contain non-numeric IMDb values.
            }
        }
        return new MatchCandidate(title.tmdbId(), mediaType(title.mediaType()), title.title(), title.year(),
                title.genres(), title.keywords(), List.of(), title.cast(), List.of(), title.overview(), imdbRating);
    }

    private static BacktestResult summarize(List<Prediction> predictions, int requestedLimit,
                                            int candidatesAvailable, boolean aborted, long rateLimitResponses) {
        if (predictions.isEmpty()) {
            return new BacktestResult(requestedLimit, candidatesAvailable, List.of(), aborted,
                    rateLimitResponses, null, null);
        }
        long correct = predictions.stream()
                .filter(prediction -> (prediction.percent() >= 50) == prediction.actualLiked())
                .count();
        double brierScore = predictions.stream()
                .mapToDouble(prediction -> {
                    double probability = prediction.percent() / 100.0;
                    double actual = prediction.actualLiked() ? 1.0 : 0.0;
                    return Math.pow(probability - actual, 2);
                })
                .average()
                .orElseThrow();
        return new BacktestResult(requestedLimit, candidatesAvailable, predictions, aborted, rateLimitResponses,
                (double) correct / predictions.size(), brierScore);
    }

    private static String mediaType(String value) {
        return "movie".equalsIgnoreCase(value) ? "movie" : "tv";
    }

    private static String safe(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    public record Prediction(String title, String mediaType, Integer year, double actualRating,
                             boolean actualLiked, int percent, String source) {}

    public record BacktestResult(int requestedLimit, int candidatesAvailable, List<Prediction> predictions,
                                 boolean abortedForRateLimits, long rateLimitResponses,
                                 Double accuracy, Double brierScore) {
        public BacktestResult {
            predictions = List.copyOf(predictions);
        }
    }
}
