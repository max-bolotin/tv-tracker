package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import com.tvtracker.controller.SseController;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TasteProfileContextBuilderTest {
    @TempDir
    Path tempDir;

    @Test
    void computesCandidateGenreStatsSelectsAndDeduplicatesInformativeTitles() throws Exception {
        JsonStorageService storage = storage();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        TitleDossier ratedDossier = dossier("tv:3", 3, "medium", List.of("cerebral/philosophical"));
        storage.writeSharedJson("title-dossiers.json", List.of(ratedDossier));
        TasteProfileContextBuilder builder = builder(storage, now, 7.0, 12, 8, 10, 5, 30, 5000);
        TasteProfile profile = profile(List.of(
                rated("Top", 1, 2024, 9.5, "7.0", List.of("Science Fiction", "Drama"), List.of(), "Top overview"),
                rated("Bottom", 2, 2021, 2.0, "8.5", List.of("Comedy"), List.of(), "Bottom overview"),
                rated("Closest", 3, 2020, 6.0, "6.0", List.of("science fiction"), List.of("robot"), "Closest overview"),
                rated("Low Sci-Fi", 4, 2019, 5.0, "5.0", List.of("Science Fiction"), List.of(), "Low overview"),
                rated("Other Top", 5, 2023, 8.0, "8.0", List.of("Drama"), List.of(), "Other overview")));
        MatchCandidate candidate = candidate();
        TitleDossier candidateDossier = dossier("tv:42", 42, "high", List.of("cerebral/philosophical"));

        TasteProfileContextBuilder.ProfileContext context =
                builder.build(profile, candidate, candidateDossier, "Stage B system");

        assertThat(context.ratedCount()).isEqualTo(5);
        assertThat(context.meanRating()).isEqualTo(6.1);
        assertThat(context.likedShare()).isEqualTo(40.0);
        assertThat(context.genreStatistics()).containsExactly(
                new TasteProfileContextBuilder.GenreStatistic("Science Fiction", 3, 6.833333333333333, 1, 1),
                new TasteProfileContextBuilder.GenreStatistic("Drama", 2, 8.75, 2, 0));
        assertThat(context.selectedTitles()).extracting(item -> item.title().title())
                .containsExactlyInAnyOrder("Top", "Bottom", "Closest", "Low Sci-Fi", "Other Top");
        assertThat(context.selectedTitles().stream().filter(item -> item.title().title().equals("Closest"))
                .findFirst().orElseThrow().dossier()).isEqualTo(ratedDossier);
        assertThat(context.userMessage()).contains("share rated 7.0+: 40.0%",
                "note: -", "dossier:", "Strong atmosphere.", "The tone may divide viewers.",
                "genres Science Fiction; overview excerpt: Low overview");
        assertThat(context.userMessage()).doesNotContain("cast");
    }

    @Test
    void usesSharedTitleMetadataForGenreStatsAndClosestRatedTitleSelection() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonStorageService storage = storage();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        storage.writeSharedJson(TitleMetaService.CACHE_FILE, Map.of(
                "tv:1", new TitleMetaService.TitleMeta(
                        List.of("Science Fiction"), List.of("space opera"), now),
                "tv:2", new TitleMetaService.TitleMeta(
                        List.of("Comedy"), List.of("sitcom"), now)));
        TitleMetaService titleMeta = new TitleMetaService(storage,
                new TmdbProvider("", "", "", mapper), Clock.fixed(now, ZoneOffset.UTC));
        DossierService dossiers = new DossierService(storage,
                new TmdbProvider("", "", "", mapper), List.of(), mapper,
                Clock.fixed(now, ZoneOffset.UTC), 1500, "test-v1");
        TasteProfileContextBuilder builder = new TasteProfileContextBuilder(
                dossiers, mapper, 7.0, 0, 0, 1, 0, 30, 5000, titleMeta);
        TasteProfile profile = profile(List.of(
                rated("Space Title", 1, 2024, 9.0, null, List.of(), List.of(), "Space overview"),
                rated("Comedy Title", 2, 2020, 3.0, null, List.of(), List.of(), "Comedy overview")));
        MatchCandidate candidate = new MatchCandidate(42, "tv", "Candidate", 2025,
                List.of("Science Fiction"), List.of("space opera"), List.of(), List.of(), List.of(),
                "Candidate overview", null);

        TasteProfileContextBuilder.ProfileContext context =
                builder.build(profile, candidate, null, "");

        assertThat(context.genreStatistics()).containsExactly(
                new TasteProfileContextBuilder.GenreStatistic("Science Fiction", 1, 9.0, 1, 0));
        assertThat(context.selectedTitles()).singleElement()
                .satisfies(selected -> {
                    assertThat(selected.title().title()).isEqualTo("Space Title");
                    assertThat(selected.overlapCount()).isEqualTo(2);
                });
    }

    @Test
    void usesStoredOverviewFallbackForLegacyRatedTitlesWithoutDossiers() throws Exception {
        TasteProfileContextBuilder builder = builder(storage(), Instant.parse("2026-01-01T00:00:00Z"),
                7.0, 12, 8, 10, 5, 30, 5000);
        TasteProfile.RatedTitle legacy = new TasteProfile.RatedTitle(
                "Legacy", "TV", 2018, 6.5, null, null);
        TasteProfile profile = profile(List.of(legacy));

        TasteProfileContextBuilder.ProfileContext context =
                builder.build(profile, candidate(), null, "");

        assertThat(context.selectedTitles()).hasSize(1);
        assertThat(context.selectedTitles().getFirst().fallbackMetadata()).isEqualTo("genres n/a; overview excerpt: n/a");
        assertThat(context.userMessage()).contains("title=\"Legacy\" (2018, tv)", "genres: []", "overview excerpt: n/a");
    }

    @Test
    void shortensDossiersBeforeDroppingSelectedTitlesToMeetTokenBudget() throws Exception {
        JsonStorageService storage = storage();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        String longValue = "long dossier detail ".repeat(20);
        List<String> tags = new ArrayList<>();
        for (int i = 0; i < 10; i++) tags.add(longValue + i);
        TitleDossier firstDossier = dossier("tv:1", 1, "medium", tags);
        TitleDossier secondDossier = dossier("tv:2", 2, "medium", tags);
        storage.writeSharedJson("title-dossiers.json", List.of(firstDossier, secondDossier));
        TasteProfileContextBuilder builder = builder(storage, now, 7.0, 12, 8, 10, 5, 30, 400);
        TasteProfile profile = profile(List.of(
                rated("One", 1, 2024, 9.0, "8.0", List.of("Science Fiction"), List.of(), "One overview"),
                rated("Two", 2, 2020, 2.0, "6.0", List.of("Comedy"), List.of(), "Two overview")));

        TasteProfileContextBuilder.ProfileContext context =
                builder.build(profile, candidate(), null, "S".repeat(80));

        assertThat(context.selectedTitles()).hasSize(2);
        assertThat(context.estimatedInputTokens()).isLessThanOrEqualTo(400);
        assertThat(context.userMessage()).doesNotContain(longValue);
    }

    @Test
    void backfillPriorityCountsTopBottomAndTitlesSelectedAsNeighbors() throws Exception {
        TasteProfileContextBuilder builder = builder(storage(), Instant.parse("2026-01-01T00:00:00Z"),
                7.0, 1, 1, 1, 0, 30, 5000);
        TasteProfile profile = profile(List.of(
                rated("High Neighbor", 3, 2024, 9.5, "8.0",
                        List.of("Science Fiction"), List.of(), "High"),
                rated("Low", 1, 2020, 2.0, "4.0", List.of("Comedy"), List.of(), "Low"),
                rated("Genre Neighbor", 2, 2022, 6.0, "6.0",
                        List.of("Science Fiction"), List.of(), "Middle")));

        Map<String, Integer> priorities = builder.backfillPriorities(profile, Map.of());

        assertThat(priorities).containsEntry("tv:3", 2)
                .containsEntry("tv:1", 1)
                .containsEntry("tv:2", 1);
    }

    private JsonStorageService storage() throws Exception {
        return new JsonStorageService(tempDir.resolve("users").toString() + "\\",
                new ObjectMapper(), new SseController());
    }

    private TasteProfileContextBuilder builder(JsonStorageService storage, Instant now, double threshold,
                                               int top, int bottom, int closest, int disagreements,
                                               int total, int tokenLimit) {
        ObjectMapper mapper = new ObjectMapper();
        DossierService dossiers = new DossierService(storage,
                new TmdbProvider("", "", "", mapper), List.of(), mapper,
                Clock.fixed(now, ZoneOffset.UTC), 1500, "test-v1");
        return new TasteProfileContextBuilder(dossiers, mapper, threshold, top, bottom, closest,
                disagreements, total, tokenLimit);
    }

    private static TasteProfile profile(List<TasteProfile.RatedTitle> rated) {
        double mean = rated.stream().mapToDouble(TasteProfile.RatedTitle::rating).average().orElse(0);
        return new TasteProfile(rated.size(), mean, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), rated);
    }

    private static TasteProfile.RatedTitle rated(String title, long tmdbId, int year, double rating,
                                                 String imdb, List<String> genres, List<String> keywords,
                                                 String overview) {
        return new TasteProfile.RatedTitle(title, "tv", year, rating, imdb,
                List.of("DO_NOT_SEND_CAST"), tmdbId, genres, keywords, overview);
    }

    private MatchCandidate candidate() {
        return new MatchCandidate(42, "tv", "Murderbot", 2025, List.of("Science Fiction", "Drama"),
                List.of("robot"), List.of(), List.of("DO_NOT_SEND_CANDIDATE_CAST"), List.of(),
                "A security unit protects humans.", 8.1);
    }

    private static TitleDossier dossier(String key, long id, String knowledge, List<String> tags) {
        return new TitleDossier(key, "tv", id, "test-v1", Instant.parse("2026-01-01T00:00:00Z"),
                knowledge, "Neutral summary.", tags,
                new TitleDossier.Scales(3, 2, 4, 3, 4, 5, 2, 1), "genre fans",
                new TitleDossier.Adaptation(false, "", "none"),
                List.of(new TitleDossier.ReceptionPoint("Strong atmosphere.", "critics")),
                List.of(new TitleDossier.ReceptionPoint("Some pacing issues.", "audience")),
                List.of("The tone may divide viewers."), "You like thoughtful stories.",
                "You prefer faster pacing.");
    }
}
