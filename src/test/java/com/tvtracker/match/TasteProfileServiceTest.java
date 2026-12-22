package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import com.tvtracker.controller.SseController;
import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TasteProfileServiceTest {
    private final TasteProfileService service = new TasteProfileService();
    @TempDir
    Path tempDir;

    @Test
    void profileHashUsesCanonicalRatedTitleOrderAndMetadataInputs() {
        TasteProfile.RatedTitle first = new TasteProfile.RatedTitle(
                "Example One", "TV", 2020, 9.0, null, List.of("Actor A"), 1L,
                List.of("Drama"), List.of(), "First overview");
        TasteProfile.RatedTitle second = new TasteProfile.RatedTitle(
                "Example Two", "movie", 2021, 4.0, null, List.of("Actor B"), 2L,
                List.of("Comedy"), List.of(), "Second overview");
        Map<String, Double> firstGenreOrder = new LinkedHashMap<>();
        firstGenreOrder.put("Drama", 2.0);
        firstGenreOrder.put("Comedy", -1.0);
        Map<String, Double> secondGenreOrder = new LinkedHashMap<>();
        secondGenreOrder.put("Comedy", -1.0);
        secondGenreOrder.put("Drama", 2.0);

        TasteProfile firstProfile = new TasteProfile(2, 6.5, firstGenreOrder, Map.of(), Map.of(),
                Map.of("Actor A", 1.0), Map.of(), List.of(first, second));
        TasteProfile reorderedProfile = new TasteProfile(2, 6.5, secondGenreOrder, Map.of(), Map.of(),
                Map.of("Actor B", -1.0), Map.of(), List.of(
                new TasteProfile.RatedTitle("Example Two", "MOVIE", 2021, 4.0, null,
                        List.of("Actor B"), 2L, List.of("Comedy"), List.of(), "Second overview"),
                new TasteProfile.RatedTitle("Example One", "tv", 2020, 9.0, null,
                        List.of("Actor A"), 1L, List.of("Drama"), List.of(), "First overview")));
        TasteProfile changedRating = new TasteProfile(2, 6.0, secondGenreOrder, Map.of(), Map.of(),
                Map.of(), Map.of(), List.of(
                new TasteProfile.RatedTitle("Example One", "tv", 2020, 8.0, null,
                        List.of(), 1L, List.of(), List.of(), null), second));
        TasteProfile changedMetadata = new TasteProfile(2, 6.5, firstGenreOrder, Map.of(), Map.of(),
                Map.of(), Map.of(), List.of(
                new TasteProfile.RatedTitle("Example One", "tv", 2020, 9.0, null,
                        List.of("Actor A"), 1L, List.of("Thriller"), List.of(), "Changed overview"),
                second));

        assertThat(service.profileHash(firstProfile)).isEqualTo(service.profileHash(reorderedProfile));
        assertThat(service.profileHash(firstProfile)).isNotEqualTo(service.profileHash(changedRating));
        assertThat(service.profileHash(firstProfile)).isNotEqualTo(service.profileHash(changedMetadata));
    }

    @Test
    void buildsGenreAndKeywordAffinityFromSharedTitleMetadata() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonStorageService storage = new JsonStorageService(tempDir.resolve("users").toString() + "\\",
                mapper, new SseController());
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        storage.writeSharedJson(TitleMetaService.CACHE_FILE, Map.of(
                "tv:1", new TitleMetaService.TitleMeta(
                        List.of("Science Fiction"), List.of("space opera"), now),
                "movie:2", new TitleMetaService.TitleMeta(
                        List.of("Comedy"), List.of("sitcom"), now)));
        TitleMetaService titleMeta = new TitleMetaService(storage,
                new TmdbProvider("", "", "", mapper), Clock.fixed(now, ZoneOffset.UTC));
        TrackedShow highRated = ratedShow(1, 9.0);

        TasteProfile profile = new TasteProfileService(titleMeta).build(
                List.of(highRated), List.of(ratedMovie(2, 4.0)));

        assertThat(profile.ratedTitles().getFirst().genres()).containsExactly("Science Fiction");
        assertThat(profile.ratedTitles().getFirst().keywords()).containsExactly("space opera");
        assertThat(profile.genreAffinity()).containsEntry("science fiction", 2.5)
                .containsEntry("comedy", -2.5);
        assertThat(profile.keywordAffinity()).containsEntry("space opera", 2.5)
                .containsEntry("sitcom", -2.5);
    }

    @Test
    void missingTitleMetadataLeavesRatedTitleUsableWithoutGenresOrKeywords() {
        TrackedShow show = ratedShow(1, 7.0);

        TasteProfile profile = service.build(List.of(show), List.of());

        assertThat(profile.ratedTitles()).hasSize(1);
        assertThat(profile.ratedTitles().getFirst().genres()).isEmpty();
        assertThat(profile.ratedTitles().getFirst().keywords()).isEmpty();
        assertThat(profile.genreAffinity()).isEmpty();
    }

    private static TrackedShow ratedShow(long tmdbId, double rating) {
        TrackedShow show = new TrackedShow();
        show.tmdbId = tmdbId;
        show.title = "Rated title " + tmdbId;
        show.personalRating = rating;
        return show;
    }

    private static MovieEntry ratedMovie(long tmdbId, double rating) {
        MovieEntry movie = new MovieEntry();
        movie.tmdbId = tmdbId;
        movie.title = "Rated movie " + tmdbId;
        movie.personalRating = rating;
        return movie;
    }
}
