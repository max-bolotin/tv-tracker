package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import com.tvtracker.controller.SseController;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.provider.DossierSourceMetadata;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DossierBackfillSchedulerTest {
    @TempDir
    Path tempDir;

    @Test
    void backfillsOneTitlePerRunInStepTwoSelectionPriorityOrder() throws Exception {
        Fixture fixture = fixture(true, true, true);

        assertThat(fixture.scheduler.runBackfillBatch()).isEqualTo(1);
        assertThat(fixture.provider.calls).isEqualTo(1);
        assertThat(fixture.provider.lastUserMessage).contains("Title: High Neighbor");
        assertThat(fixture.provider.lastUserMessage).doesNotContain("private-user-id", "9.5", "2.0", "6.0");
        assertThat(fixture.dossiers.findAllCached()).containsKey("tv:3");

        assertThat(fixture.scheduler.runBackfillBatch()).isEqualTo(1);
        assertThat(fixture.provider.calls).isEqualTo(2);
        assertThat(fixture.dossiers.findAllCached()).hasSize(2);
        verify(fixture.matchService, times(2)).reserveLlmCall(eq("private-user-id"), any(Instant.class));
    }

    @Test
    void featureFlagAndDailyLimitPreventBackfillCalls() throws Exception {
        Fixture disabled = fixture(false, true, true);
        assertThat(disabled.scheduler.runBackfillBatch()).isZero();
        assertThat(disabled.provider.calls).isZero();
        verify(disabled.matchService, never()).reserveLlmCall(any(), any());

        Fixture capped = fixture(true, false, true);
        assertThat(capped.scheduler.runBackfillBatch()).isZero();
        assertThat(capped.provider.calls).isZero();
        verify(capped.matchService).reserveLlmCall(eq("private-user-id"), any(Instant.class));
    }

    @Test
    void cooledDownProvidersAreSkipped() throws Exception {
        Fixture fixture = fixture(true, true, false);

        assertThat(fixture.scheduler.runBackfillBatch()).isZero();

        assertThat(fixture.provider.calls).isZero();
        verify(fixture.matchService, never()).reserveLlmCall(any(), any());
    }

    private Fixture fixture(boolean enabled, boolean withinDailyLimit, boolean providerAvailable)
            throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        List<TrackedShow> shows = List.of(
                show(3, "High Neighbor", 9.5, "Science Fiction"),
                show(1, "Low", 2.0, "Comedy"),
                show(2, "Genre Neighbor", 6.0, "Science Fiction"));
        JsonStorageService storage = new JsonStorageService(
                tempDir.resolve("users-" + enabled + "-" + withinDailyLimit + "-" + providerAvailable).toString() + "\\",
                mapper, new SseController()) {
            @Override
            public synchronized List<String> listUserIds() {
                return List.of("private-user-id");
            }

            @Override
            public synchronized List<TrackedShow> loadForImport(String userId) {
                return shows;
            }
        };
        MovieStorageService movieStorage = mock(MovieStorageService.class);
        when(movieStorage.listUserIds()).thenReturn(List.of());
        when(movieStorage.load("private-user-id")).thenReturn(List.of());
        MatchService matchService = mock(MatchService.class);
        when(matchService.reserveLlmCall(eq("private-user-id"), any(Instant.class)))
                .thenReturn(withinDailyLimit);

        FakeProvider provider = new FakeProvider(providerAvailable);
        DossierService dossiers = new DossierService(storage, new TmdbProvider("", "", "", mapper),
                List.of(provider), mapper, clock, 1500, "test-v1");
        TasteProfileContextBuilder contextBuilder = new TasteProfileContextBuilder(
                dossiers, mapper, 7.0, 1, 1, 1, 0, 30, 5000);
        DossierBackfillScheduler scheduler = new DossierBackfillScheduler(storage, movieStorage,
                new TasteProfileService(), contextBuilder, dossiers, matchService, clock, enabled, 1);
        return new Fixture(scheduler, dossiers, provider, matchService);
    }

    private static TrackedShow show(long tmdbId, String title, double rating, String genre) {
        TrackedShow show = new TrackedShow();
        show.tmdbId = tmdbId;
        show.title = title;
        show.firstAirYear = 2020;
        show.personalRating = rating;
        show.overview = "Overview for " + title;
        show.matchGenres = new ArrayList<>(List.of(genre));
        return show;
    }

    private record Fixture(DossierBackfillScheduler scheduler, DossierService dossiers,
                           FakeProvider provider, MatchService matchService) {}

    private static final class FakeProvider implements DossierTextProvider {
        private final boolean providerAvailable;
        private int calls;
        private String lastUserMessage;

        private FakeProvider(boolean providerAvailable) {
            this.providerAvailable = providerAvailable;
        }

        @Override public String name() { return "groq"; }

        @Override public boolean available(Instant now) { return providerAvailable; }

        @Override
        public Optional<ProviderTextResponse> generateText(String systemPrompt, String userMessage,
                                                           int maxCompletionTokens) {
            calls++;
            lastUserMessage = userMessage;
            return Optional.of(new ProviderTextResponse("groq",
                    "{\"knowledge\":\"high\",\"one_line\":\"A concise neutral title summary.\"}",
                    200, "stop", "total_tokens=100"));
        }
    }
}
