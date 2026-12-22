package com.tvtracker.match;

import com.tvtracker.controller.SseController;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.provider.MetadataService;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MatchServiceReliabilityTest {
    @TempDir
    Path tempDir;

    @Test
    void candidateFailureDoesNotCacheOrInvokeProviders() throws Exception {
        Fixture fixture = fixture();
        when(fixture.metadata.fetchDetails(eq(42L), isNull(), eq(false)))
                .thenThrow(new IllegalStateException("TMDB unavailable"));

        assertThatThrownBy(() -> fixture.service.compute("user", 42, "tv", false))
                .isInstanceOf(CandidateUnavailableException.class);

        assertThat(fixture.cache.load()).isEmpty();
        verify(fixture.metadata, times(1)).fetchDetails(eq(42L), isNull(), eq(false));
    }

    @Test
    void backtestUsesNeutralFallbackWhenMinimumRatingsAreNotMet() throws Exception {
        Fixture fixture = fixture(5000, 10);
        TasteProfile profile = new TasteProfile(1, 9.0, java.util.Map.of(), java.util.Map.of(),
                java.util.Map.of(), java.util.Map.of(), java.util.Map.of(),
                List.of(new TasteProfile.RatedTitle("Rated", "tv", 2020, 9.0, null,
                        List.of(), 1L, List.of(), List.of(), null)));

        MatchService.BacktestPrediction result = fixture.service.predictForBacktest(
                "user", profile, new MatchCandidate(42, "tv", "Candidate", 2025,
                        List.of(), List.of(), List.of(), List.of(), List.of(), "overview", 8.0));

        assertThat(result.percent()).isEqualTo(50);
        assertThat(result.heuristicPercent()).isEqualTo(50);
        assertThat(result.llmPercent()).isNull();
    }

    @Test
    void oversizedStageBInputFallsBackToHeuristic() throws Exception {
        Fixture fixture = fixture(1);
        when(fixture.metadata.fetchDetails(eq(42L), isNull(), eq(false))).thenReturn(candidate());

        MatchScoreResult result = fixture.service.compute("user", 42, "tv", false);

        assertThat(result.source()).isEqualTo("HEURISTIC");
        assertThat(result.providerWarning()).contains("profile is too large");
        assertThat(fixture.cache.load()).isEmpty();
    }

    @Test
    void exhaustedProvidersProduceHeuristicWithUserFacingWarning() throws Exception {
        Fixture fixture = fixture();
        when(fixture.metadata.fetchDetails(eq(42L), isNull(), eq(false))).thenReturn(candidate());

        MatchScoreResult result = fixture.service.compute("user", 42, "tv", false);

        assertThat(result.source()).isEqualTo("HEURISTIC");
        assertThat(result.providerWarning()).contains("AI providers are unavailable");
        assertThat(fixture.cache.load()).isEmpty();
    }

    @Test
    void refreshRequestsDuringCooldownReuseTheRecentHeuristicResult() throws Exception {
        Fixture fixture = fixture();
        when(fixture.metadata.fetchDetails(eq(42L), isNull(), eq(false))).thenReturn(candidate());

        MatchScoreResult first = fixture.service.compute("user", 42, "tv", false);
        MatchScoreResult second = fixture.service.compute("user", 42, "tv", true);

        assertThat(first.source()).isEqualTo("HEURISTIC");
        assertThat(second.source()).isEqualTo("HEURISTIC");
        assertThat(second.cached()).isTrue();
        verify(fixture.metadata, times(1)).fetchDetails(eq(42L), isNull(), eq(false));
    }

    @Test
    void concurrentIdenticalRequestsShareOneComputation() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch candidateStarted = new CountDownLatch(1);
        CountDownLatch releaseCandidate = new CountDownLatch(1);
        when(fixture.metadata.fetchDetails(eq(42L), isNull(), eq(false))).thenAnswer(invocation -> {
            candidateStarted.countDown();
            if (!releaseCandidate.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test did not release candidate lookup");
            }
            return candidate();
        });

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> fixture.service.compute("user", 42, "tv", false));
            assertThat(candidateStarted.await(5, TimeUnit.SECONDS)).isTrue();
            var second = executor.submit(() -> fixture.service.compute("user", 42, "tv", true));
            releaseCandidate.countDown();

            assertThat(first.get(5, TimeUnit.SECONDS).percent())
                    .isEqualTo(second.get(5, TimeUnit.SECONDS).percent());
        } finally {
            releaseCandidate.countDown();
        }
        verify(fixture.metadata, times(1)).fetchDetails(eq(42L), isNull(), eq(false));
    }

    private Fixture fixture() throws Exception {
        return fixture(5000);
    }

    private Fixture fixture(int maxInputTokens) throws Exception {
        return fixture(maxInputTokens, 1);
    }

    private Fixture fixture(int maxInputTokens, int minRatings) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        JsonStorageService shows = new JsonStorageService(
                tempDir.resolve("users-" + System.nanoTime()).toString() + "\\", mapper, new SseController());
        TrackedShow rated = new TrackedShow();
        rated.tmdbId = 1L;
        rated.title = "Rated title";
        rated.firstAirYear = 2020;
        rated.personalRating = 9.0;
        rated.matchGenres = new ArrayList<>(List.of("Drama"));
        shows.saveAll("user", List.of(rated));
        MovieStorageService movies = new MovieStorageService(
                tempDir.resolve("movies-" + System.nanoTime()).toString() + "\\", "", mapper, new SseController());
        MetadataService metadata = mock(MetadataService.class);
        MatchProviderChain chain = new MatchProviderChain(List.of(), List.of());
        DossierService dossiers = new DossierService(shows, new TmdbProvider("", "", "", mapper), chain,
                mapper, clock, 1500, "test-v1");
        TasteProfileContextBuilder context = new TasteProfileContextBuilder(
                dossiers, mapper, 7.0, 4, 2, 2, 0, 10, maxInputTokens);
        MatchScoreStorage cache = new MatchScoreStorage(
                tempDir.resolve("cache-" + System.nanoTime() + ".json").toFile(), mapper, clock);
        UserAiProviderSettingsService settings = new UserAiProviderSettingsService(
                new UserAiProviderSettingsStorage(tempDir.resolve("settings").toString(), mapper), mapper);
        MatchService service = new MatchService(shows, movies, metadata, new TasteProfileService(),
                new HeuristicMatchScorer(minRatings), chain, cache, dossiers, context,
                new MatchJudgmentParser(mapper, 60), settings, clock, Duration.ofDays(30),
                Duration.ofSeconds(30), 1000, 60, 0.15, 0.85, 7.0, 2500, 60, "test-v1", false);
        return new Fixture(service, metadata, cache);
    }

    private static TrackedShow candidate() {
        TrackedShow show = new TrackedShow();
        show.tmdbId = 42L;
        show.title = "Candidate";
        show.firstAirYear = 2025;
        show.overview = "Candidate overview";
        show.matchGenres = new ArrayList<>(List.of("Drama"));
        return show;
    }

    private record Fixture(MatchService service, MetadataService metadata, MatchScoreStorage cache) {}
}
