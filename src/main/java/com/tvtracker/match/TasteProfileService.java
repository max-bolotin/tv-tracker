package com.tvtracker.match;

import com.tvtracker.model.Actor;
import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class TasteProfileService {

    public TasteProfile build(List<TrackedShow> shows, List<MovieEntry> movies) {
        List<RatedItem> rated = new ArrayList<>();
        List<TasteProfile.RatedTitle> ratedTitles = new ArrayList<>();
        if (shows != null) {
            for (TrackedShow show : shows) {
                if (show != null && show.personalRating != null) {
                    rated.add(new RatedItem(show.personalRating, show.imdbRating,
                            show.firstAirYear, null, null, null,
                            names(show.cast), null));
                    ratedTitles.add(new TasteProfile.RatedTitle(show.title, "TV", show.firstAirYear,
                            show.personalRating, show.imdbRating, displayNames(show.cast), show.tmdbId,
                            safeList(show.matchGenres), List.of(), show.overview));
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
                    rated.add(new RatedItem(movie.personalRating, movie.imdbRating, year,
                            null, null, null, names(movie.cast), null));
                    ratedTitles.add(new TasteProfile.RatedTitle(movie.title, "movie", year,
                            movie.personalRating, movie.imdbRating, displayNames(movie.cast), movie.tmdbId,
                            safeList(movie.matchGenres), List.of(), movie.overview));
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
        return new TasteProfile(rated.size(), mean, Map.of(), Map.of(), Map.of(),
                castAffinity, yearAffinity, ratedTitles);
    }

    public String profileHash(TasteProfile profile) {
        try {
            String source = profile.ratingCount() + "|" + profile.meanRating() + "|" +
                    profile.genreAffinity() + "|" + profile.castAffinity() + "|" + profile.ratedTitles();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder hash = new StringBuilder();
            for (byte value : bytes) hash.append(String.format("%02x", value));
            return hash.substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("Could not hash taste profile", e);
        }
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

    private record RatedItem(double rating, String imdbRating, Integer year,
                             String genre, String keyword, String creator,
                             List<String> cast, String network) {}
}
