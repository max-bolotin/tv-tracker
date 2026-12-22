package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import com.tvtracker.controller.SseController;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.provider.MetadataService;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MatchBacktestServiceTest {
    @TempDir
    Path tempDir;

    private JsonStorageService showStorage;
    private MovieStorageService movieStorage;
    private TasteProfileService tasteProfileService;
    private List<TrackedShow> ratedShows;

    @BeforeEach
    void setUp() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String usersPath = tempDir.resolve("users").toString() + "\\";
        showStorage = new JsonStorageService(usersPath, mapper, new SseController());
        movieStorage = new MovieStorageService(
                usersPath, tempDir.resolve("movies").toString(), mapper, new SseController());
        tasteProfileService = new TasteProfileService();
        ratedShows = List.of(
                ratedShow(1, "Alpha", 8.0),
                ratedShow(2, "Beta", 5.0),
                ratedShow(3, "Gamma", 9.0),
                ratedShow(4, "Delta", 6.0));
        showStorage.saveAll("test-user", ratedShows);
    }

    @Test
    void leaveOneOutExcludesCandidateAndReportsAccuracyAndBrierScore() throws Exception {
        MatchService matchService = mock(MatchService.class);
        when(matchService.predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class)))
                .thenAnswer(invocation -> {
                    TasteProfile profile = invocation.getArgument(1);
                    MatchCandidate candidate = invocation.getArgument(2);
                    assertThat(profile.ratedTitles()).noneMatch(title -> title.tmdbId() == candidate.tmdbId());
                    int percent = candidate.tmdbId() == 1 || candidate.tmdbId() == 3 ? 60 : 40;
                    return result(percent);
                });
        MatchBacktestService service = new MatchBacktestService(
                showStorage, movieStorage, tasteProfileService, matchService, 7.0);

        MatchBacktestService.BacktestResult result = service.run("test-user", 2, 2);

        assertThat(result.predictions()).hasSize(2);
        assertThat(result.candidatesAvailable()).isEqualTo(4);
        assertThat(result.predictions()).allSatisfy(prediction ->
                assertThat(prediction.actualLiked()).isEqualTo(prediction.percent() >= 50));
        assertThat(result.accuracy()).isEqualTo(1.0);
        assertThat(result.brierScore()).isCloseTo(0.16,
                org.assertj.core.data.Offset.offset(0.0000000001));
        assertThat(result.abortedForRateLimits()).isFalse();
    }

    @Test
    void repeated429ResponsesStopTheBacktestEarly() throws Exception {
        MatchService matchService = mock(MatchService.class);
        when(matchService.rateLimitResponseCount()).thenReturn(0L, 1L, 2L, 2L);
        when(matchService.predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class)))
                .thenReturn(result(60), result(40));
        MatchBacktestService service = new MatchBacktestService(
                showStorage, movieStorage, tasteProfileService, matchService, 7.0);

        MatchBacktestService.BacktestResult result = service.run("test-user", 4, 2);

        assertThat(result.predictions()).hasSize(2);
        assertThat(result.rateLimitResponses()).isEqualTo(2);
        assertThat(result.abortedForRateLimits()).isTrue();
        assertThat(result.candidatesAvailable()).isEqualTo(4);
        verify(matchService, org.mockito.Mockito.times(2))
                .predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class));
    }

    @Test
    void retriesTheSameRateLimitedTitleAfterCooldownInsteadOfRecordingHeuristic() throws Exception {
        MatchService matchService = mock(MatchService.class);
        AtomicInteger cooldownChecks = new AtomicInteger();
        OpenAiCompatibleClient cooldown = cooldownClient(() -> cooldownChecks.incrementAndGet() > 1);
        AtomicInteger predictions = new AtomicInteger();
        when(matchService.predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class)))
                .thenAnswer(invocation -> predictions.getAndIncrement() == 0
                        ? new MatchService.BacktestPrediction(40, "HEURISTIC", 40, null, List.of(cooldown))
                        : new MatchService.BacktestPrediction(75, "LLM", 50, 80));
        MatchBacktestService service = new MatchBacktestService(
                showStorage, movieStorage, tasteProfileService, matchService, 7.0);

        MatchBacktestService.BacktestResult result = service.run("test-user", 1, 10);

        assertThat(predictions).hasValue(2);
        assertThat(result.predictions()).hasSize(1);
        assertThat(result.predictions().getFirst().source()).isEqualTo("LLM");
        assertThat(result.predictions().getFirst().llmPercent()).isEqualTo(80);
        assertThat(result.abortedForRateLimits()).isFalse();
    }

    @Test
    void abortsAfterTwoCooldownRetriesWithoutAddingHeuristicRow() throws Exception {
        MatchService matchService = mock(MatchService.class);
        AtomicInteger cooldownChecks = new AtomicInteger();
        OpenAiCompatibleClient cooldown = cooldownClient(() -> {
            int check = cooldownChecks.incrementAndGet();
            return check == 2 || check == 4;
        });
        AtomicInteger predictions = new AtomicInteger();
        when(matchService.predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class)))
                .thenAnswer(invocation -> {
                    predictions.incrementAndGet();
                    return new MatchService.BacktestPrediction(40, "HEURISTIC", 40, null, List.of(cooldown));
                });
        MatchBacktestService service = new MatchBacktestService(
                showStorage, movieStorage, tasteProfileService, matchService, 7.0);

        MatchBacktestService.BacktestResult result = service.run("test-user", 1, 10);

        assertThat(predictions).hasValue(3);
        assertThat(result.predictions()).isEmpty();
        assertThat(result.abortedForRateLimits()).isTrue();
    }

    @Test
    void cooldownWaitHasADeadline() throws Exception {
        OpenAiCompatibleClient cooldown = cooldownClient(() -> false);

        assertThat(MatchBacktestService.awaitCooldowns(List.of(cooldown), Duration.ofMillis(20))).isFalse();
    }

    @Test
    void reportsBlendMetricsAndBaselineFromRawPredictionsWithoutRepeatingPredictions() throws Exception {
        MatchService matchService = mock(MatchService.class);
        when(matchService.predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class)))
                .thenAnswer(invocation -> {
                    MatchCandidate candidate = invocation.getArgument(2);
                    boolean actualLiked = candidate.tmdbId() == 1 || candidate.tmdbId() == 3;
                    int heuristic = actualLiked ? 20 : 80;
                    int llm = actualLiked ? 90 : 10;
                    return new MatchService.BacktestPrediction(llm, "LLM", heuristic, llm);
                });
        MatchBacktestService service = new MatchBacktestService(
                showStorage, movieStorage, tasteProfileService, matchService, 7.0);

        MatchBacktestService.BacktestResult result = service.run("test-user", 4, 2);

        assertThat(result.predictions()).hasSize(4);
        assertThat(result.predictions()).allSatisfy(prediction -> {
            assertThat(prediction.heuristicPercent()).isIn(20, 80);
            assertThat(prediction.llmPercent()).isIn(10, 90);
        });
        assertThat(result.blends()).extracting(MatchBacktestService.BlendResult::heuristicWeight)
                .containsExactly(0.0, 0.15, 0.4, 1.0);
        assertThat(result.blends().get(0).accuracy()).isEqualTo(1.0);
        assertThat(result.blends().get(0).brierScore()).isCloseTo(0.01,
                org.assertj.core.data.Offset.offset(0.0000000001));
        assertThat(result.blends().get(1).brierScore()).isCloseTo(0.042025,
                org.assertj.core.data.Offset.offset(0.0000000001));
        assertThat(result.blends().get(2).brierScore()).isCloseTo(0.1444,
                org.assertj.core.data.Offset.offset(0.0000000001));
        assertThat(result.blends().get(3).accuracy()).isZero();
        assertThat(result.blends().get(3).brierScore()).isCloseTo(0.64,
                org.assertj.core.data.Offset.offset(0.0000000001));
        assertThat(result.baselineBrierScore()).isCloseTo(4.0 / 9.0,
                org.assertj.core.data.Offset.offset(0.0000000001));
        verify(matchService, org.mockito.Mockito.times(4))
                .predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class));
    }

    @Test
    void blendMetricsUseOnlyPredictionsWithAnLlmScore() throws Exception {
        MatchService matchService = mock(MatchService.class);
        when(matchService.predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class)))
                .thenAnswer(invocation -> {
                    MatchCandidate candidate = invocation.getArgument(2);
                    boolean actualLiked = candidate.tmdbId() == 1 || candidate.tmdbId() == 3;
                    int heuristic = actualLiked ? 20 : 80;
                    if (candidate.tmdbId() == 3 || candidate.tmdbId() == 4) {
                        return new MatchService.BacktestPrediction(heuristic, "HEURISTIC", heuristic, null);
                    }
                    int llm = actualLiked ? 90 : 10;
                    return new MatchService.BacktestPrediction(llm, "LLM", heuristic, llm);
                });
        MatchBacktestService service = new MatchBacktestService(
                showStorage, movieStorage, tasteProfileService, matchService, 7.0);

        MatchBacktestService.BacktestResult result = service.run("test-user", 4, 2);

        assertThat(result.predictions()).hasSize(4);
        assertThat(result.predictions()).filteredOn(prediction -> prediction.llmPercent() != null).hasSize(2);
        assertThat(result.blends().get(0).accuracy()).isEqualTo(1.0);
        assertThat(result.blends().get(0).brierScore()).isCloseTo(0.01,
                org.assertj.core.data.Offset.offset(0.0000000001));
        assertThat(result.blends().get(3).accuracy()).isZero();
        assertThat(result.blends().get(3).brierScore()).isCloseTo(0.64,
                org.assertj.core.data.Offset.offset(0.0000000001));
    }

    @Test
    void omitsBlendMetricsWhenNoPredictionsHaveAnLlmScore() throws Exception {
        MatchService matchService = mock(MatchService.class);
        when(matchService.predictForBacktest(eq("test-user"), any(TasteProfile.class), any(MatchCandidate.class)))
                .thenAnswer(invocation -> {
                    MatchCandidate candidate = invocation.getArgument(2);
                    int heuristic = candidate.tmdbId() % 2 == 1 ? 80 : 20;
                    return new MatchService.BacktestPrediction(heuristic, "HEURISTIC", heuristic, null);
                });
        MatchBacktestService service = new MatchBacktestService(
                showStorage, movieStorage, tasteProfileService, matchService, 7.0);

        MatchBacktestService.BacktestResult result = service.run("test-user", 4, 2);

        assertThat(result.blends()).isEmpty();
    }

    @Test
    void uncachedPredictionDoesNotWriteMatchCache() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        MatchProviderChain chain = new MatchProviderChain(List.of(), List.of());
        DossierService dossierService = new DossierService(showStorage,
                new TmdbProvider("", "", "", mapper), List.of(), mapper, clock, 1500, "backtest-test");
        TasteProfileContextBuilder contextBuilder = new TasteProfileContextBuilder(
                dossierService, mapper, 7.0, 12, 8, 10, 5, 30, 5000);
        MatchScoreStorage cache = new MatchScoreStorage(tempDir.resolve("match-scores.json").toFile(), mapper, clock);
        MatchService matchService = new MatchService(showStorage, movieStorage, mock(MetadataService.class),
                tasteProfileService, new HeuristicMatchScorer(1), chain, cache, dossierService, contextBuilder,
                new MatchJudgmentParser(mapper, 45),
                new UserAiProviderSettingsService(new UserAiProviderSettingsStorage(
                        tempDir.resolve("provider-settings").toString(), mapper), mapper),
                clock, Duration.ofDays(30), Duration.ofSeconds(5),
                0, 2, 0.6, 0.4, 7.0, 2500, 45, "backtest-v1", false);
        TasteProfile profile = tasteProfileService.build(ratedShows, List.of());

        MatchService.BacktestPrediction result = matchService.predictForBacktest("test-user", profile,
                new MatchCandidate(42, "tv", "Candidate", 2024, List.of(), List.of(),
                        List.of(), List.of(), List.of(), null, 8.0));

        assertThat(result.source()).isEqualTo("HEURISTIC");
        assertThat(cache.load()).isEmpty();
    }

    private static TrackedShow ratedShow(long tmdbId, String title, double rating) {
        TrackedShow show = new TrackedShow();
        show.tmdbId = tmdbId;
        show.title = title;
        show.personalRating = rating;
        show.firstAirYear = 2020;
        show.imdbRating = "7.0";
        show.matchGenres = new ArrayList<>(List.of("Drama"));
        return show;
    }

    private static MatchService.BacktestPrediction result(int percent) {
        return new MatchService.BacktestPrediction(percent, "LLM", percent, percent);
    }

    private static OpenAiCompatibleClient cooldownClient(java.util.function.BooleanSupplier available) {
        return new OpenAiCompatibleClient("retry-test", "", "", "", Duration.ofSeconds(1),
                Duration.ZERO, new ObjectMapper(), java.net.http.HttpClient.newHttpClient()) {
            @Override
            public boolean available(Instant now) {
                return available.getAsBoolean();
            }
        };
    }
}
