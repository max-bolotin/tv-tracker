package com.tvtracker.provider;

import com.sun.net.httpserver.HttpServer;
import com.tvtracker.model.TrackedShow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TmdbProviderTvRatingTest {
    private HttpServer server;
    private String detailsResponse;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            String body = exchange.getRequestURI().getPath().endsWith("/credits")
                    ? "{\"cast\":[]}" : detailsResponse;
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
    void fetchDetailsMapsTmdbVoteAverageWhenVotesExist() {
        detailsResponse = """
                {"id":171802,"name":"Blade Runner 2099","vote_average":7.6,"vote_count":125}
                """;

        TrackedShow show = provider().fetchDetails(171802);

        assertEquals(7.6, show.tmdbRating);
        assertEquals(7.6, show.metaCopy().tmdbRating);
    }

    @Test
    void fetchDetailsLeavesRatingAbsentWhenTmdbHasNoVotes() {
        detailsResponse = """
                {"id":171802,"name":"Blade Runner 2099","vote_average":7.6,"vote_count":0}
                """;

        TrackedShow show = provider().fetchDetails(171802);

        assertNull(show.tmdbRating);
    }

    private TmdbProvider provider() {
        return new TmdbProvider(
                "test-key",
                "http://localhost:" + server.getAddress().getPort() + "/3",
                "https://images.example",
                new ObjectMapper());
    }
}
