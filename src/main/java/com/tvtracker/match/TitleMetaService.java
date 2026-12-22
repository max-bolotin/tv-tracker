package com.tvtracker.match;

import tools.jackson.core.type.TypeReference;
import tools.jackson.core.JacksonException;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class TitleMetaService {
    private static final Logger log = LoggerFactory.getLogger(TitleMetaService.class);
    public static final String CACHE_FILE = "title-meta.json";
    private static final Duration TTL = Duration.ofDays(180);
    private static final TypeReference<Map<String, TitleMeta>> CACHE_TYPE = new TypeReference<>() {};
    private static final TitleMeta EMPTY = new TitleMeta(List.of(), List.of(), null);

    private final JsonStorageService storage;
    private final TmdbProvider tmdbProvider;
    private final Clock clock;
    private Map<String, TitleMeta> cache;

    public TitleMetaService(JsonStorageService storage, TmdbProvider tmdbProvider, Clock clock) {
        this.storage = storage;
        this.tmdbProvider = tmdbProvider;
        this.clock = clock;
    }

    public TitleMeta find(String mediaType, Long tmdbId) {
        if (tmdbId == null || tmdbId <= 0) return EMPTY;
        TitleMeta titleMeta = entries().get(key(mediaType, tmdbId));
        return isFresh(titleMeta) ? titleMeta : EMPTY;
    }

    public boolean needsRefresh(String mediaType, long tmdbId) {
        return !isFresh(entries().get(key(mediaType, tmdbId)));
    }

    public boolean isConfigured() {
        return tmdbProvider.isConfigured();
    }

    public boolean refresh(String mediaType, long tmdbId) throws IOException {
        if (tmdbId <= 0 || !tmdbProvider.isConfigured()) return false;
        var metadata = tmdbProvider.fetchTitleMetadata(mediaType, tmdbId);
        if (metadata.isEmpty()) return false;

        TitleMeta titleMeta = new TitleMeta(metadata.get().genres(), metadata.get().keywords(), clock.instant());
        synchronized (this) {
            Map<String, TitleMeta> updated = new LinkedHashMap<>(entries());
            updated.put(key(mediaType, tmdbId), titleMeta);
            storage.writeSharedJson(CACHE_FILE, updated);
            cache = updated;
        }
        return true;
    }

    public static String key(String mediaType, long tmdbId) {
        return ("movie".equalsIgnoreCase(mediaType) ? "movie" : "tv") + ":" + tmdbId;
    }

    private boolean isFresh(TitleMeta titleMeta) {
        return titleMeta != null && titleMeta.fetchedAt() != null
                && !titleMeta.fetchedAt().plus(TTL).isBefore(clock.instant());
    }

    private synchronized Map<String, TitleMeta> entries() {
        if (cache != null) return new LinkedHashMap<>(cache);
        try {
            Map<String, TitleMeta> stored = storage.readSharedJson(CACHE_FILE, CACHE_TYPE, Map.of());
            cache = new LinkedHashMap<>(stored);
            return new LinkedHashMap<>(cache);
        } catch (JacksonException e) {
            log.warn("Ignoring malformed shared title metadata cache {}", CACHE_FILE, e);
            cache = new LinkedHashMap<>();
            return new LinkedHashMap<>(cache);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read shared title metadata", e);
        }
    }

    public record TitleMeta(List<String> genres, List<String> keywords, Instant fetchedAt) {
        public TitleMeta {
            genres = normalizeNames(genres);
            keywords = normalizeNames(keywords);
        }

        private static List<String> normalizeNames(List<String> names) {
            if (names == null) return List.of();
            return names.stream().filter(name -> name != null && !name.isBlank())
                    .map(String::trim).distinct().toList();
        }
    }
}
