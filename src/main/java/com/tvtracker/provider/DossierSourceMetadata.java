package com.tvtracker.provider;

import java.util.List;

public record DossierSourceMetadata(
        String tagline,
        String status,
        Integer seasons,
        Integer episodes,
        List<String> genres,
        List<String> keywords,
        List<String> reviews
) {
    public DossierSourceMetadata {
        genres = genres == null ? List.of() : List.copyOf(genres);
        keywords = keywords == null ? List.of() : List.copyOf(keywords);
        reviews = reviews == null ? List.of() : List.copyOf(reviews);
    }

    public DossierSourceMetadata(String tagline, String status, Integer seasons, Integer episodes,
                                 List<String> keywords, List<String> reviews) {
        this(tagline, status, seasons, episodes, List.of(), keywords, reviews);
    }

    public static DossierSourceMetadata empty() {
        return new DossierSourceMetadata(null, null, null, null, List.of(), List.of(), List.of());
    }
}
