package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.tvtracker.controller.SseController;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class TitleMetaServiceTest {
    @TempDir
    Path tempDir;

    private HttpServer server;
    private final List<String> requestPaths = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requestPaths.add(path);
            boolean movie = path.startsWith("/3/movie/");
            int id = path.contains("/43") ? 43 : 42;
            String body;
            if (path.endsWith("/keywords")) {
                String field = movie ? "keywords" : "results";
                body = "{\"id\":" + id + ",\"" + field + "\":[{\"id\":1,\"name\":\"mystery\"}]}";
            } else {
                body = "{\"id\":" + id + ",\"genres\":[{\"id\":18,\"name\":\"Drama\"}]}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void refreshStoresTmdbGenresAndKeywordsWithoutFetchingReviews() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonStorageService storage = storage(mapper);
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        TitleMetaService service = new TitleMetaService(storage, tmdb(mapper), clock);

        assertThat(service.refresh("tv", 42)).isTrue();

        assertThat(service.find("tv", 42L).genres()).containsExactly("Drama");
        assertThat(service.find("tv", 42L).keywords()).containsExactly("mystery");
        assertThat(requestPaths).containsExactly("/3/tv/42", "/3/tv/42/keywords");
        assertThat(storage.listUserIds()).containsExactly("default");
    }

    @Test
    void refreshReadsMovieKeywordsFromTmdbMovieResponseShape() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        TitleMetaService service = new TitleMetaService(storage(mapper), tmdb(mapper),
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

        assertThat(service.refresh("movie", 43)).isTrue();

        assertThat(service.find("movie", 43L).keywords()).containsExactly("mystery");
        assertThat(requestPaths).containsExactly("/3/movie/43", "/3/movie/43/keywords");
    }

    @Test
    void staleMetadataIsNotReturned() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonStorageService storage = storage(mapper);
        Instant now = Instant.parse("2026-07-01T00:00:00Z");
        storage.writeSharedJson(TitleMetaService.CACHE_FILE, java.util.Map.of(
                "tv:42", new TitleMetaService.TitleMeta(
                        List.of("Drama"), List.of("mystery"), now.minusSeconds(181L * 24 * 60 * 60))));
        TitleMetaService service = new TitleMetaService(storage, tmdb(mapper),
                Clock.fixed(now, ZoneOffset.UTC));

        assertThat(service.find("tv", 42L).genres()).isEmpty();
        assertThat(service.needsRefresh("tv", 42)).isTrue();
    }

    @Test
    void malformedMetadataCacheFallsBackToAnEmptyCache() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonStorageService storage = storage(mapper);
        Files.createDirectories(tempDir.resolve("users"));
        Files.writeString(tempDir.resolve("users").resolve(TitleMetaService.CACHE_FILE), "{broken");
        TitleMetaService service = new TitleMetaService(storage, tmdb(mapper),
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

        assertThat(service.find("tv", 42L).genres()).isEmpty();
        assertThat(service.needsRefresh("tv", 42)).isTrue();
    }

    private JsonStorageService storage(ObjectMapper mapper) throws Exception {
        return new JsonStorageService(tempDir.resolve("users").toString() + "\\",
                mapper, new SseController());
    }

    private TmdbProvider tmdb(ObjectMapper mapper) {
        return new TmdbProvider("test-key",
                "http://localhost:" + server.getAddress().getPort() + "/3",
                "https://images.example", mapper);
    }
}
