package com.tvtracker.storage;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import com.tvtracker.controller.SseController;
import com.tvtracker.exception.InvalidImportException;
import com.tvtracker.model.ImportExportPayload;
import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.MovieStatus;
import com.tvtracker.model.RatingAspects;
import com.tvtracker.model.Season;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.model.WatchStatus;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class DataImportService {
    private static final List<ShowSection> SHOW_SECTIONS = List.of(
            new ShowSection("shows", WatchStatus.WATCHING_NOW),
            new ShowSection("watchlist_shows", WatchStatus.NOT_WATCHED),
            new ShowSection("up_to_date_shows", WatchStatus.UP_TO_DATE),
            new ShowSection("finished_shows", WatchStatus.FINISHED),
            new ShowSection("stopped_shows", WatchStatus.DROPPED));

    private final ObjectMapper mapper;
    private final ImportService showImporter;
    private final JsonStorageService showStorage;
    private final MovieStorageService movieStorage;
    private final SseController sse;
    private final Map<String, Object> userLocks = new ConcurrentHashMap<>();

    public DataImportService(
            ObjectMapper mapper,
            ImportService showImporter,
            JsonStorageService showStorage,
            MovieStorageService movieStorage,
            SseController sse) {
        this.mapper = mapper;
        this.showImporter = showImporter;
        this.showStorage = showStorage;
        this.movieStorage = movieStorage;
        this.sse = sse;
    }

    public ImportSummary importData(InputStream input, String userId) throws IOException {
        JsonNode root;
        try {
            root = mapper.readTree(input);
        } catch (JacksonException e) {
            throw new InvalidImportException("Import file is not valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new InvalidImportException("Import file must contain a JSON object");
        }

        int version = validateVersion(root);
        boolean showsPresent = false;
        for (ShowSection section : SHOW_SECTIONS) {
            if (root.has(section.key())) {
                showsPresent = true;
                JsonNode value = root.get(section.key());
                if (!value.isArray()) {
                    throw new InvalidImportException("Import key '" + section.key() + "' must be an array");
                }
            }
        }
        validateShowRatingAspects(root);
        boolean moviesPresent = root.has("movies");
        List<MovieEntry> movies = moviesPresent ? validateMovies(root.get("movies")) : null;

        ImportExportPayload payload;
        try {
            ObjectNode showPayload = (ObjectNode) root.deepCopy();
            showPayload.remove("movies");
            payload = mapper.treeToValue(showPayload, ImportExportPayload.class);
        } catch (JacksonException e) {
            throw new InvalidImportException("Import file contains invalid show data", e);
        }
        payload.version = version;

        ImportService.ResolvedImport resolved = showsPresent
                ? showImporter.resolveWithSource(payload)
                : new ImportService.ResolvedImport(List.of(), List.of());
        List<TrackedShow> importedShows = resolved.shows().stream()
                .map(ImportService.ImportedShow::show)
                .toList();

        Object userLock = userLocks.computeIfAbsent(userId, ignored -> new Object());
        synchronized (userLock) {
            MovieStorageService.ImportFileSnapshot movieSnapshot =
                    moviesPresent ? movieStorage.snapshotForImport(userId) : null;
            if (moviesPresent) {
                List<MovieEntry> storedMovies = movieStorage.load(userId);
                preserveMovieIdsForDifferentEntries(movies, storedMovies);
                preserveMovieAspects(movies, storedMovies);
                movies.forEach(movie ->
                        movie.ratingAspects = RatingAspects.copyAndValidate(movie.ratingAspects));
                validateRatingAspectOwnership(movies.stream()
                        .map(movie -> new RatingAspectOwner(movie.personalRating, movie.ratingAspects)).toList(),
                        "movies");
            }
            List<TrackedShow> showsToWrite = null;
            if (showsPresent) {
                List<TrackedShow> current = showStorage.loadForImport(userId);
                preserveExistingRatings(importedShows, current);
                importedShows.forEach(show ->
                        show.ratingAspects = RatingAspects.copyAndValidate(show.ratingAspects));
                validateRatingAspectOwnership(importedShows.stream()
                        .map(show -> new RatingAspectOwner(show.personalRating, show.ratingAspects)).toList(),
                        "shows");
                showsToWrite = mergeShowSections(current, resolved.shows(), root);
                ensureImportedShowsPresent(resolved.shows(), showsToWrite);
            }

            boolean movieWriteAttempted = false;
            try {
                // Keep movies first: if the show write fails, the movie snapshot is rolled back below.
                if (moviesPresent) {
                    movieWriteAttempted = true;
                    movieStorage.replaceForImport(userId, movies);
                }
                if (showsPresent) {
                    showStorage.replaceForImport(userId, showsToWrite);
                }
            } catch (IOException | RuntimeException e) {
                if (movieWriteAttempted) {
                    try {
                        movieStorage.restoreAfterFailedImport(movieSnapshot);
                    } catch (IOException rollbackFailure) {
                        e.addSuppressed(rollbackFailure);
                    }
                }
                throw new IOException("Import failed; the previous data was restored where possible", e);
            }
        }

        if (showsPresent) {
            sse.broadcast();
        }
        if (moviesPresent) {
            sse.broadcastMoviesChanged();
        }
        return new ImportSummary(showsPresent ? importedShows.size() : 0,
                moviesPresent ? movies.size() : 0, resolved.stubTitles());
    }

    private static void preserveMovieIdsForDifferentEntries(
            List<MovieEntry> importedMovies, List<MovieEntry> storedMovies) {
        Map<String, Long> storedTmdbIdsByMovieId = new HashMap<>();
        for (MovieEntry storedMovie : storedMovies) {
            if (storedMovie.id != null) {
                storedTmdbIdsByMovieId.put(storedMovie.id, storedMovie.tmdbId);
            }
        }

        Set<String> importedIds = new HashSet<>();
        importedMovies.forEach(movie -> importedIds.add(movie.id));
        for (MovieEntry importedMovie : importedMovies) {
            if (!storedTmdbIdsByMovieId.containsKey(importedMovie.id)
                    || Objects.equals(storedTmdbIdsByMovieId.get(importedMovie.id), importedMovie.tmdbId)) {
                continue;
            }

            importedIds.remove(importedMovie.id);
            do {
                importedMovie.id = UUID.randomUUID().toString();
            } while (storedTmdbIdsByMovieId.containsKey(importedMovie.id)
                    || !importedIds.add(importedMovie.id));
        }
    }

    private static void preserveMovieAspects(List<MovieEntry> imported, List<MovieEntry> stored) {
        Map<Long, MovieEntry> storedByTmdbId = new HashMap<>();
        for (MovieEntry movie : stored) {
            if (movie.tmdbId != null) {
                storedByTmdbId.put(movie.tmdbId, movie);
            }
        }
        for (MovieEntry movie : imported) {
            if (movie.ratingAspects == null && movie.personalRating != null && movie.tmdbId != null) {
                MovieEntry existing = storedByTmdbId.get(movie.tmdbId);
                if (existing != null && existing.ratingAspects != null) {
                    movie.ratingAspects = new HashMap<>(existing.ratingAspects);
                }
            }
        }
    }

    private static void validateShowRatingAspects(JsonNode root) {
        for (ShowSection section : SHOW_SECTIONS) {
            JsonNode entries = root.get(section.key());
            if (entries == null || !entries.isArray()) {
                continue;
            }
            for (int index = 0; index < entries.size(); index++) {
                JsonNode entry = entries.get(index);
                if (entry.isObject()) {
                    try {
                        Map<String, Integer> aspects = RatingAspects.fromJson(entry.get("ratingAspects"),
                                section.key() + "[" + index + "].ratingAspects");
                        JsonNode personalRating = entry.has("personal_rating")
                                ? entry.get("personal_rating") : entry.get("personalRating");
                        if (aspects != null && !aspects.isEmpty()
                                && (personalRating == null || personalRating.isNull())) {
                            throw new IllegalArgumentException(section.key() + "[" + index
                                    + "].ratingAspects requires a personal rating");
                        }
                    } catch (IllegalArgumentException e) {
                        throw new InvalidImportException(e.getMessage(), e);
                    }
                }
            }
        }
    }

    private static int validateVersion(JsonNode root) {
        JsonNode versionNode = root.get("version");
        if (versionNode == null) {
            return 1;
        }
        if (!versionNode.isIntegralNumber() || !versionNode.canConvertToInt()) {
            throw new InvalidImportException("Import version must be an integer");
        }
        int version = versionNode.asInt();
        if (version < 1 || version > 2) {
            throw new InvalidImportException("Unsupported import version: " + version + " (supported: 1-2)");
        }
        return version;
    }

    private List<MovieEntry> validateMovies(JsonNode moviesNode) {
        if (moviesNode == null || moviesNode.isNull()) {
            throw new InvalidImportException("Import key 'movies' must be an array, not null");
        }
        if (!moviesNode.isArray()) {
            throw new InvalidImportException("Import key 'movies' must be an array");
        }

        List<MovieEntry> movies = new ArrayList<>();
        Set<Long> tmdbIds = new HashSet<>();
        Set<String> movieIds = new HashSet<>();
        for (int index = 0; index < moviesNode.size(); index++) {
            JsonNode node = moviesNode.get(index);
            String fieldPrefix = "movies[" + index + "]";
            if (!node.isObject()) {
                throw new InvalidImportException(fieldPrefix + " must be an object");
            }
            JsonNode tmdbIdNode = node.get("tmdbId");
            if (tmdbIdNode == null || !tmdbIdNode.isIntegralNumber()
                    || !tmdbIdNode.canConvertToLong() || tmdbIdNode.asLong() <= 0) {
                throw new InvalidImportException(fieldPrefix + ".tmdbId must be a positive integer");
            }
            long tmdbId = tmdbIdNode.asLong();
            if (!tmdbIds.add(tmdbId)) {
                throw new InvalidImportException("Duplicate movie tmdbId: " + tmdbId);
            }

            MovieEntry movie;
            try {
                ObjectNode movieNode = (ObjectNode) node.deepCopy();
                movieNode.remove("lastRefreshedAt");
                movie = mapper.treeToValue(movieNode, MovieEntry.class);
            } catch (JacksonException e) {
                throw new InvalidImportException(fieldPrefix + " contains invalid movie data", e);
            }
            movie.tmdbId = tmdbId;
            try {
                movie.ratingAspects = RatingAspects.fromJson(
                        node.get("ratingAspects"), fieldPrefix + ".ratingAspects");
            } catch (IllegalArgumentException e) {
                throw new InvalidImportException(e.getMessage(), e);
            }

            JsonNode statusNode = node.get("status");
            if (statusNode == null || statusNode.isNull()) {
                movie.status = MovieStatus.PLANNED;
            } else if (!statusNode.isTextual()) {
                throw new InvalidImportException(fieldPrefix + ".status must be PLANNED or WATCHED");
            } else {
                try {
                    movie.status = MovieStatus.valueOf(statusNode.asText().trim().toUpperCase(java.util.Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw new InvalidImportException(fieldPrefix + ".status must be PLANNED or WATCHED");
                }
            }

            JsonNode ratingNode = node.get("personalRating");
            if (ratingNode != null && !ratingNode.isNull()) {
                if (!ratingNode.isNumber()) {
                    throw new InvalidImportException(fieldPrefix + ".personalRating must be a number or null");
                }
                double rating = ratingNode.asDouble();
                if (!Double.isFinite(rating) || rating < 0 || rating > 10
                        || Math.abs(rating * 2 - Math.rint(rating * 2)) > 0.000001) {
                    throw new InvalidImportException(fieldPrefix
                            + ".personalRating must be between 0 and 10 in 0.5 steps");
                }
                movie.personalRating = rating;
            } else {
                movie.personalRating = null;
            }
            if (movie.ratingAspects != null && !movie.ratingAspects.isEmpty() && movie.personalRating == null) {
                throw new InvalidImportException(fieldPrefix + ".ratingAspects requires a personal rating");
            }

            JsonNode castNode = node.get("cast");
            if (castNode != null && !castNode.isNull() && !castNode.isArray()) {
                throw new InvalidImportException(fieldPrefix + ".cast must be an array or null");
            }
            if (movie.cast == null) {
                movie.cast = new ArrayList<>();
            }

            JsonNode mediaTypeNode = node.get("mediaType");
            if (mediaTypeNode != null) {
                if (!mediaTypeNode.isTextual()
                        || !"movie".equalsIgnoreCase(mediaTypeNode.asText())) {
                    throw new InvalidImportException(fieldPrefix + ".mediaType must be 'movie' or omitted");
                }
            }
            movie.mediaType = com.tvtracker.model.MediaType.MOVIE;

            JsonNode watchedDateNode = node.get("watchedDate");
            if (watchedDateNode != null && !watchedDateNode.isNull()) {
                if (!watchedDateNode.isTextual() || movie.status != MovieStatus.WATCHED) {
                    throw new InvalidImportException(fieldPrefix + ".watchedDate is only allowed for WATCHED movies");
                }
                try {
                    LocalDate.parse(watchedDateNode.asText());
                } catch (java.time.format.DateTimeParseException e) {
                    throw new InvalidImportException(fieldPrefix + ".watchedDate must be a valid ISO date");
                }
            }

            JsonNode idNode = node.get("id");
            if (idNode != null && !idNode.isNull() && !idNode.isTextual()) {
                throw new InvalidImportException(fieldPrefix + ".id must be a string or null");
            }
            if (idNode == null || idNode.isNull() || movie.id == null
                    || !movie.id.matches("[A-Za-z0-9_-]{1,64}")) {
                movie.id = UUID.randomUUID().toString();
            }
            if (!movieIds.add(movie.id)) {
                throw new InvalidImportException("Duplicate movie id: " + movie.id);
            }
            movie.lastRefreshedAt = null;
            movies.add(movie);
        }
        return movies;
    }

    private static List<TrackedShow> mergeShowSections(
            List<TrackedShow> current, List<ImportService.ImportedShow> imported, JsonNode root) {
        List<TrackedShow> merged = new ArrayList<>(current);
        Set<Long> importedTmdbIds = imported.stream()
                .map(ImportService.ImportedShow::show)
                .map(show -> show.tmdbId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        merged.removeIf(show -> show.tmdbId != null && importedTmdbIds.contains(show.tmdbId));
        for (ShowSection section : SHOW_SECTIONS) {
            if (!root.has(section.key())) {
                continue;
            }
            merged.removeIf(show -> show.watchStatus == section.status());
            imported.stream()
                    .filter(show -> show.sourceSection() == section.status())
                    .map(ImportService.ImportedShow::show)
                    .forEach(merged::add);
        }
        return merged;
    }

    private static void ensureImportedShowsPresent(
            List<ImportService.ImportedShow> imported, List<TrackedShow> merged) {
        Set<String> mergedIds = merged.stream()
                .map(show -> show.id)
                .collect(java.util.stream.Collectors.toSet());
        for (ImportService.ImportedShow importedShow : imported) {
            if (!mergedIds.contains(importedShow.show().id)) {
                throw new IllegalStateException("Imported show was not present in merged data: "
                        + importedShow.show().title);
            }
        }
    }

    private static void preserveExistingRatings(List<TrackedShow> imported, List<TrackedShow> current) {
        Map<Long, TrackedShow> currentByTmdbId = new HashMap<>();
        for (TrackedShow show : current) {
            if (show.tmdbId != null) {
                currentByTmdbId.put(show.tmdbId, show);
            }
        }
        for (TrackedShow show : imported) {
            TrackedShow existing = currentByTmdbId.get(show.tmdbId);
            if (existing == null) {
                continue;
            }
            if (show.imdbRating == null) show.imdbRating = existing.imdbRating;
            if (show.tmdbRating == null) show.tmdbRating = existing.tmdbRating;
            if (show.rtRating == null) show.rtRating = existing.rtRating;
            if (show.ratingsUpdatedAt == null) show.ratingsUpdatedAt = existing.ratingsUpdatedAt;
            if (show.ratingLastFetched == null) show.ratingLastFetched = existing.ratingLastFetched;
            if (show.ratingAspects == null && show.personalRating != null && existing.ratingAspects != null) {
                show.ratingAspects = new HashMap<>(existing.ratingAspects);
            }
            Map<Integer, Season> existingSeasons = new HashMap<>();
            if (existing.seasons != null) {
                existing.seasons.forEach(season -> existingSeasons.put(season.number, season));
            }
            if (show.seasons == null) {
                continue;
            }
            for (Season season : show.seasons) {
                Season oldSeason = existingSeasons.get(season.number);
                if (oldSeason != null) {
                    if (season.imdbRating == null) season.imdbRating = oldSeason.imdbRating;
                    if (season.rtRating == null) season.rtRating = oldSeason.rtRating;
                    if (season.ratingsUpdatedAt == null) season.ratingsUpdatedAt = oldSeason.ratingsUpdatedAt;
                }
            }
        }
    }

    public record ImportSummary(int showsImported, int moviesImported, List<String> failedTitles) {}

    private static void validateRatingAspectOwnership(List<RatingAspectOwner> owners, String section) {
        for (int index = 0; index < owners.size(); index++) {
            RatingAspectOwner owner = owners.get(index);
            if (owner.aspects() != null && !owner.aspects().isEmpty() && owner.personalRating() == null) {
                throw new InvalidImportException(section + "[" + index + "].ratingAspects requires a personal rating");
            }
        }
    }

    private record RatingAspectOwner(Double personalRating, Map<String, Integer> aspects) {}

    private record ShowSection(String key, WatchStatus status) {}
}
