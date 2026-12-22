package com.tvtracker.match;

import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

@Service
public class MatchBacktestService {
    private static final Logger log = LoggerFactory.getLogger(MatchBacktestService.class);
    private static final List<Double> HEURISTIC_BLEND_WEIGHTS = List.of(0.0, 0.15, 0.4, 1.0);
    private static final int MAX_RATE_LIMIT_RETRIES = 2;
    private static final long COOLDOWN_POLL_MILLIS = 100;
    private static final Duration MAX_COOLDOWN_WAIT = Duration.ofSeconds(30);
    private final JsonStorageService showStorage;
    private final MovieStorageService movieStorage;
    private final TasteProfileService tasteProfileService;
    private final MatchService matchService;
    private final double likedThreshold;
    private final Duration titleDelay;

    public MatchBacktestService(JsonStorageService showStorage, MovieStorageService movieStorage,
                                TasteProfileService tasteProfileService, MatchService matchService,
                                @Value("${features.ai-match.liked-threshold:7.0}") double likedThreshold) {
        this(showStorage, movieStorage, tasteProfileService, matchService, likedThreshold, Duration.ZERO);
    }

    @Autowired
    public MatchBacktestService(JsonStorageService showStorage, MovieStorageService movieStorage,
                                TasteProfileService tasteProfileService, MatchService matchService,
                                @Value("${features.ai-match.liked-threshold:7.0}") double likedThreshold,
                                @Value("${features.ai-match.backtest.delay:PT0S}") Duration titleDelay) {
        this.showStorage = showStorage;
        this.movieStorage = movieStorage;
        this.tasteProfileService = tasteProfileService;
        this.matchService = matchService;
        this.likedThreshold = likedThreshold;
        this.titleDelay = titleDelay;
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
        for (int candidateIndex = 0; candidateIndex < candidates.size(); candidateIndex++) {
            TasteProfile.RatedTitle ratedTitle = candidates.get(candidateIndex);
            TasteProfile leaveOneOut = tasteProfileService.build(
                    withoutShow(shows, ratedTitle), withoutMovie(movies, ratedTitle));
            MatchCandidate candidate = candidate(ratedTitle);
            MatchService.BacktestPrediction result = null;
            boolean retryLimitReached = false;
            boolean cooldownWaitExpired = false;
            for (int retry = 0; retry <= MAX_RATE_LIMIT_RETRIES; retry++) {
                result = matchService.predictForBacktest(userId, leaveOneOut, candidate);
                if (result.retryableProviders().isEmpty()) break;
                if (retry == MAX_RATE_LIMIT_RETRIES) {
                    retryLimitReached = true;
                    log.warn("AI Match backtest exhausted retries for title=\"{}\" progress={}/{}",
                            ratedTitle.title(), predictions.size(), candidates.size());
                    break;
                }
                log.warn("AI Match backtest rate-limited for title=\"{}\"; retry {}/{} after provider cooldown "
                                + "progress={}/{}",
                        ratedTitle.title(), retry + 1, MAX_RATE_LIMIT_RETRIES,
                        predictions.size(), candidates.size());
                if (!awaitCooldowns(result.retryableProviders(), MAX_COOLDOWN_WAIT)) {
                    log.warn("AI Match backtest stopped waiting for provider cooldown title=\"{}\"",
                            ratedTitle.title());
                    cooldownWaitExpired = true;
                    break;
                }
            }
            if (retryLimitReached || cooldownWaitExpired) {
                abortedForRateLimits = true;
                break;
            }
            if (result == null) throw new IllegalStateException("Backtest prediction was not produced");
            boolean actualLiked = ratedTitle.rating() >= likedThreshold;
            double baselineProbability = likedShare(leaveOneOut);
            predictions.add(new Prediction(ratedTitle.title(), ratedTitle.mediaType(), ratedTitle.year(),
                    ratedTitle.rating(), actualLiked, result.percent(), result.heuristicPercent(),
                    result.llmPercent(), baselineProbability, result.source()));

            log.info("AI Match backtest progress {}/{} title=\"{}\"",
                    predictions.size(), candidates.size(), ratedTitle.title());
            if (matchService.rateLimitResponseCount() - initialRateLimits >= maxRateLimitResponses) {
                abortedForRateLimits = true;
                break;
            }
            if (candidateIndex + 1 < candidates.size()) sleep(titleDelay);
        }

        predictions.sort(Comparator.comparing((Prediction prediction) -> safe(prediction.title()))
                .thenComparing(prediction -> safe(prediction.mediaType()))
                .thenComparing(prediction -> prediction.year() == null ? 0 : prediction.year()));
        return summarize(predictions, limit, allCandidates.size(), abortedForRateLimits,
                matchService.rateLimitResponseCount() - initialRateLimits);
    }

    static boolean awaitCooldowns(List<OpenAiCompatibleClient> providers, Duration maxWait) throws IOException {
        long deadline = System.nanoTime() + maxWait.toNanos();
        while (providers.stream().anyMatch(provider -> !provider.available(Instant.now()))) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return false;
            sleep(Duration.ofNanos(Math.min(Duration.ofMillis(COOLDOWN_POLL_MILLIS).toNanos(), remaining)));
        }
        return true;
    }

    private static void sleep(Duration duration) throws IOException {
        if (duration.isZero() || duration.isNegative()) return;
        try {
            long millis = duration.toMillis();
            int nanos = duration.minusMillis(millis).getNano();
            Thread.sleep(millis, nanos);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("AI Match backtest interrupted while waiting", e);
        }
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
                    rateLimitResponses, null, null, null, List.of());
        }
        long correct = predictions.stream()
                .filter(prediction -> (prediction.percent() >= 50) == prediction.actualLiked())
                .count();
        double brierScore = predictions.stream()
                .mapToDouble(prediction -> brier(prediction.percent() / 100.0, prediction.actualLiked()))
                .average()
                .orElseThrow();
        double baselineBrierScore = predictions.stream()
                .mapToDouble(prediction -> brier(
                        prediction.baselineProbability(), prediction.actualLiked()))
                .average()
                .orElseThrow();
        List<Prediction> llmPredictions = predictions.stream()
                .filter(prediction -> prediction.llmPercent() != null)
                .toList();
        List<BlendResult> blends = llmPredictions.isEmpty() ? List.of()
                : HEURISTIC_BLEND_WEIGHTS.stream()
                .map(weight -> evaluateBlend(llmPredictions, weight))
                .toList();
        return new BacktestResult(requestedLimit, candidatesAvailable, predictions, aborted, rateLimitResponses,
                (double) correct / predictions.size(), brierScore, baselineBrierScore, blends);
    }

    private double likedShare(TasteProfile profile) {
        if (profile.ratedTitles().isEmpty()) return 0.5;
        return profile.ratedTitles().stream().filter(title -> title.rating() >= likedThreshold).count()
                / (double) profile.ratedTitles().size();
    }

    private static BlendResult evaluateBlend(List<Prediction> predictions, double heuristicWeight) {
        long correct = 0;
        double brierScore = 0;
        for (Prediction prediction : predictions) {
            double llmPercent = prediction.llmPercent() == null
                    ? prediction.heuristicPercent() : prediction.llmPercent();
            double blendedPercent = prediction.heuristicPercent() * heuristicWeight
                    + llmPercent * (1 - heuristicWeight);
            boolean predictedLiked = blendedPercent >= 50;
            if (predictedLiked == prediction.actualLiked()) correct++;
            brierScore += brier(blendedPercent / 100.0, prediction.actualLiked());
        }
        return new BlendResult(heuristicWeight, (double) correct / predictions.size(),
                brierScore / predictions.size());
    }

    private static double brier(double probability, boolean actualLiked) {
        double actual = actualLiked ? 1.0 : 0.0;
        return Math.pow(probability - actual, 2);
    }

    private static String mediaType(String value) {
        return "movie".equalsIgnoreCase(value) ? "movie" : "tv";
    }

    private static String safe(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    public record Prediction(String title, String mediaType, Integer year, double actualRating,
                             boolean actualLiked, int percent, int heuristicPercent,
                             Integer llmPercent, double baselineProbability, String source) {}

    public record BlendResult(double heuristicWeight, double accuracy, double brierScore) {}

    public record BacktestResult(int requestedLimit, int candidatesAvailable, List<Prediction> predictions,
                                 boolean abortedForRateLimits, long rateLimitResponses,
                                 Double accuracy, Double brierScore, Double baselineBrierScore,
                                 List<BlendResult> blends) {
        public BacktestResult {
            predictions = List.copyOf(predictions);
            blends = List.copyOf(blends);
        }
    }
}
