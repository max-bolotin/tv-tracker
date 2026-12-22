package com.tvtracker.match;

import com.tvtracker.model.Actor;
import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

@Service
public class TasteProfileService {
    private final TitleMetaService titleMetaService;

    @Autowired
    public TasteProfileService(TitleMetaService titleMetaService) {
        this.titleMetaService = titleMetaService;
    }

    public TasteProfileService() {
        this(null);
    }

    public TasteProfile build(List<TrackedShow> shows, List<MovieEntry> movies) {
        List<RatedItem> rated = new ArrayList<>();
        List<TasteProfile.RatedTitle> ratedTitles = new ArrayList<>();
        if (shows != null) {
            for (TrackedShow show : shows) {
                if (show != null && show.personalRating != null) {
                    TitleMetaService.TitleMeta meta = titleMetaService == null
                            ? null : titleMetaService.find("tv", show.tmdbId);
                    List<String> genres = preferStored(show.matchGenres, meta == null ? List.of() : meta.genres());
                    List<String> keywords = meta == null ? List.of() : meta.keywords();
                    rated.add(new RatedItem(show.personalRating, show.firstAirYear,
                            genres, keywords, names(show.cast)));
                    ratedTitles.add(new TasteProfile.RatedTitle(show.title, "TV", show.firstAirYear,
                            show.personalRating, show.imdbRating, displayNames(show.cast), show.tmdbId,
                            genres, keywords, show.overview));
                }
            }
        }
        if (movies != null) {
            for (MovieEntry movie : movies) {
                if (movie != null && movie.personalRating != null) {
                    Integer year = null;
                    if (movie.releaseDate != null && movie.releaseDate.length() >= 4) {
                        try { year = Integer.parseInt(movie.releaseDate.substring(0, 4)); } catch (Exception ignored) {}
                    }
                    TitleMetaService.TitleMeta meta = titleMetaService == null
                            ? null : titleMetaService.find("movie", movie.tmdbId);
                    List<String> genres = preferStored(movie.matchGenres, meta == null ? List.of() : meta.genres());
                    List<String> keywords = meta == null ? List.of() : meta.keywords();
                    rated.add(new RatedItem(movie.personalRating, year, genres, keywords, names(movie.cast)));
                    ratedTitles.add(new TasteProfile.RatedTitle(movie.title, "movie", year,
                            movie.personalRating, movie.imdbRating, displayNames(movie.cast), movie.tmdbId,
                            genres, keywords, movie.overview));
                }
            }
        }
        if (rated.isEmpty()) {
            return new TasteProfile(0, 0, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of());
        }
        double mean = rated.stream().mapToDouble(RatedItem::rating).average().orElse(0);
        Map<String, Double> castAffinity = weightedAffinity(rated, (item, affinity) -> {
            item.cast().forEach(name -> affinity.merge(name, item.rating() - mean, Double::sum));
        });
        Map<String, Double> yearAffinity = new LinkedHashMap<>();
        // Years are represented as a stable "decade" affinity signal.
        Map<String, List<Double>> decadeRatings = new HashMap<>();
        rated.stream().filter(item -> item.year() != null).forEach(item ->
                decadeRatings.computeIfAbsent((item.year() / 10 * 10) + "s", ignored -> new ArrayList<>())
                        .add(item.rating()));
        decadeRatings.forEach((decade, ratings) ->
                yearAffinity.put(decade, ratings.stream().mapToDouble(v -> v - mean).average().orElse(0)));
        Map<String, Double> genreAffinity = featureAffinity(rated, RatedItem::genres, mean);
        Map<String, Double> keywordAffinity = featureAffinity(rated, RatedItem::keywords, mean);
        return new TasteProfile(rated.size(), mean, genreAffinity, keywordAffinity, Map.of(),
                castAffinity, yearAffinity, ratedTitles);
    }

    public String profileHash(TasteProfile profile) {
        try {
            List<String> ratedItems = profile.ratedTitles().stream()
                    .map(TasteProfileService::canonicalRatedTitle)
                    .sorted(Comparator.naturalOrder())
                    .toList();
            String source = profile.ratingCount() + "\n" + String.join("\n", ratedItems);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder hash = new StringBuilder();
            for (byte value : bytes) hash.append(String.format("%02x", value));
            return hash.substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("Could not hash taste profile", e);
        }
    }

    private static String identity(TasteProfile.RatedTitle title) {
        if (title.tmdbId() != null) return "id:" + title.tmdbId();
        String normalizedTitle = title.title() == null ? ""
                : title.title().trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return "title:" + normalizedTitle + "|year:" + (title.year() == null ? "" : title.year());
    }

    private static String canonicalRatedTitle(TasteProfile.RatedTitle title) {
        return field(canonicalMediaType(title.mediaType()))
                + field(identity(title))
                + field(title.title())
                + field(title.year() == null ? null : title.year().toString())
                + field(Double.toString(title.rating()))
                + field(title.imdbRating())
                + listField(title.cast())
                + listField(title.genres())
                + listField(title.keywords())
                + field(title.overview());
    }

    private static String listField(List<String> values) {
        List<String> canonical = values == null ? List.of()
                : values.stream().filter(java.util.Objects::nonNull).sorted().toList();
        return field(Integer.toString(canonical.size()))
                + canonical.stream().map(TasteProfileService::field)
                .collect(java.util.stream.Collectors.joining());
    }

    private static String field(String value) {
        return value == null ? "-1:" : value.length() + ":" + value;
    }

    private static String canonicalMediaType(String mediaType) {
        return "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
    }

    private Map<String, Double> weightedAffinity(List<RatedItem> rated,
                                                  java.util.function.BiConsumer<RatedItem, Map<String, Double>> accumulator) {
        Map<String, Double> values = new HashMap<>();
        rated.forEach(item -> accumulator.accept(item, values));
        return values;
    }

    private static List<String> names(List<Actor> cast) {
        if (cast == null) return List.of();
        return cast.stream().filter(actor -> actor != null && actor.name != null)
                .map(actor -> actor.name.trim().toLowerCase()).filter(value -> !value.isBlank()).toList();
    }

    private static List<String> displayNames(List<Actor> cast) {
        if (cast == null) return List.of();
        return cast.stream().filter(actor -> actor != null && actor.name != null)
                .map(actor -> actor.name.trim()).filter(value -> !value.isBlank()).limit(5).toList();
    }

    private static List<String> safeList(List<String> values) {
        return values == null ? List.of() : values.stream().filter(value -> value != null && !value.isBlank())
                .toList();
    }

    private static List<String> preferStored(List<String> stored, List<String> fallback) {
        List<String> values = safeList(stored);
        return values.isEmpty() ? safeList(fallback) : values;
    }

    private static Map<String, Double> featureAffinity(List<RatedItem> rated,
                                                       Function<RatedItem, List<String>> features,
                                                       double mean) {
        Map<String, List<Double>> deviations = new TreeMap<>();
        for (RatedItem item : rated) {
            features.apply(item).stream()
                    .filter(value -> value != null && !value.isBlank())
                    .map(value -> value.trim().toLowerCase(Locale.ROOT))
                    .distinct()
                    .forEach(value -> deviations.computeIfAbsent(value, ignored -> new ArrayList<>())
                            .add(item.rating() - mean));
        }
        Map<String, Double> affinity = new LinkedHashMap<>();
        deviations.forEach((feature, values) -> affinity.put(feature,
                values.stream().mapToDouble(Double::doubleValue).average().orElse(0)));
        return affinity;
    }

    private record RatedItem(double rating, Integer year, List<String> genres,
                             List<String> keywords, List<String> cast) {}
}
