package com.tvtracker.match;

import java.util.List;

public record MatchCandidate(
        long tmdbId,
        String mediaType,
        String title,
        Integer year,
        List<String> genres,
        List<String> keywords,
        List<String> creators,
        List<String> cast,
        List<String> networks,
        String overview,
        Double imdbRating
) {
    public MatchCandidate {
        genres = genres == null ? List.of() : List.copyOf(genres);
        keywords = keywords == null ? List.of() : List.copyOf(keywords);
        creators = creators == null ? List.of() : List.copyOf(creators);
        cast = cast == null ? List.of() : List.copyOf(cast);
        networks = networks == null ? List.of() : List.copyOf(networks);
    }
}
