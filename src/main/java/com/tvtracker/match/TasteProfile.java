package com.tvtracker.match;

import java.util.Map;
import java.util.List;

public record TasteProfile(
        int ratingCount,
        double meanRating,
        Map<String, Double> genreAffinity,
        Map<String, Double> keywordAffinity,
        Map<String, Double> creatorAffinity,
        Map<String, Double> castAffinity,
        Map<String, Double> networkAffinity,
        List<RatedTitle> ratedTitles
) {
    public TasteProfile {
        genreAffinity = genreAffinity == null ? Map.of() : Map.copyOf(genreAffinity);
        keywordAffinity = keywordAffinity == null ? Map.of() : Map.copyOf(keywordAffinity);
        creatorAffinity = creatorAffinity == null ? Map.of() : Map.copyOf(creatorAffinity);
        castAffinity = castAffinity == null ? Map.of() : Map.copyOf(castAffinity);
        networkAffinity = networkAffinity == null ? Map.of() : Map.copyOf(networkAffinity);
        ratedTitles = ratedTitles == null ? List.of() : List.copyOf(ratedTitles);
    }

    public TasteProfile(int ratingCount, double meanRating, Map<String, Double> genreAffinity,
                        Map<String, Double> keywordAffinity, Map<String, Double> creatorAffinity,
                        Map<String, Double> castAffinity, Map<String, Double> networkAffinity) {
        this(ratingCount, meanRating, genreAffinity, keywordAffinity, creatorAffinity,
                castAffinity, networkAffinity, List.of());
    }

    public record RatedTitle(String title, String mediaType, Integer year, double rating,
                             String imdbRating, List<String> cast, Long tmdbId,
                             List<String> genres, List<String> keywords, String overview) {
        public RatedTitle {
            cast = cast == null ? List.of() : List.copyOf(cast);
            genres = genres == null ? List.of() : List.copyOf(genres);
            keywords = keywords == null ? List.of() : List.copyOf(keywords);
        }

        public RatedTitle(String title, String mediaType, Integer year, double rating,
                          String imdbRating, List<String> cast) {
            this(title, mediaType, year, rating, imdbRating, cast, null, List.of(), List.of(), null);
        }
    }
}
