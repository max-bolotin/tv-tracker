package com.tvtracker.provider;

import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TmdbProviderDossierMetadataTest {
    private HttpServer server;
    private final List<String> paths = new ArrayList<>();
    private boolean optionalEndpointsFail;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            paths.add(path);
            int status = optionalEndpointsFail && !path.equals("/3/tv/42") ? 503 : 200;
            String body = switch (path) {
                case "/3/tv/42" -> """
                        {"tagline":"A test tagline","status":"Returning Series",
                         "number_of_seasons":2,"number_of_episodes":18,
                         "genres":[{"name":"Science Fiction"}]}
                        """;
                case "/3/tv/42/keywords" -> """
                        {"results":[{"name":"robot"},{"name":"space"}]}
                        """;
                case "/3/tv/42/reviews" -> """
                        {"results":[
                          {"content":"%s"},
                          {"content":"A second review."},
                          {"content":"A third review."},
                          {"content":"An ignored fourth review."}
                        ]}
                        """.formatted("R".repeat(400));
                default -> "{}";
            };
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void fetchesTvKeywordsReviewsAndDetailsWithoutCast() {
        DossierSourceMetadata metadata = provider().fetchDossierMetadata("tv", 42);

        assertThat(metadata.tagline()).isEqualTo("A test tagline");
        assertThat(metadata.status()).isEqualTo("Returning Series");
        assertThat(metadata.seasons()).isEqualTo(2);
        assertThat(metadata.episodes()).isEqualTo(18);
        assertThat(metadata.genres()).containsExactly("Science Fiction");
        assertThat(metadata.keywords()).containsExactly("robot", "space");
        assertThat(metadata.reviews()).hasSize(3);
        assertThat(metadata.reviews().getFirst()).hasSize(350);
        assertThat(paths).containsExactlyInAnyOrder("/3/tv/42", "/3/tv/42/keywords", "/3/tv/42/reviews");
        assertThat(paths).noneMatch(path -> path.contains("credits") || path.contains("external_ids"));
    }

    @Test
    void missingKeywordsAndReviewsFailSoft() {
        optionalEndpointsFail = true;

        DossierSourceMetadata metadata = provider().fetchDossierMetadata("tv", 42);

        assertThat(metadata.tagline()).isEqualTo("A test tagline");
        assertThat(metadata.keywords()).isEmpty();
        assertThat(metadata.reviews()).isEmpty();
    }

    private TmdbProvider provider() {
        return new TmdbProvider("test-key", "http://127.0.0.1:" + server.getAddress().getPort() + "/3",
                "https://images.example", new ObjectMapper());
    }
}
