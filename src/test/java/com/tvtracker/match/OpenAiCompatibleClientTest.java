package com.tvtracker.match;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiCompatibleClientTest {
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void sendsRatingExamplesAndParsesOpenAiCompatibleResponse() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = """
                    {"choices":[{"message":{"content":"{\\"percent\\":82,\\"confidence\\":\\"high\\",\\"reason\\":\\"You rate character-focused science fiction highly, especially Example Show at 9.0. The candidate's premise aligns with that pattern, though your history cannot guarantee enjoyment.\\"}"}}]}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        TasteProfile profile = new TasteProfile(2, 7.5, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(
                        new TasteProfile.RatedTitle("Example Show", "TV", 2021, 9.0, null,
                                List.of("DO_NOT_SEND_CAST")),
                        new TasteProfile.RatedTitle("Low Show", "TV", 2018, 6.0, null, List.of())));
        MatchCandidate candidate = new MatchCandidate(42, "tv", "Murderbot", 2025,
                List.of("Science Fiction"), List.of(), List.of(),
                List.of("DO_NOT_SEND_CANDIDATE_CAST"), List.of(), "A security unit protects humans.", null);
        OpenAiCompatibleClient client = new OpenAiCompatibleClient(
                "test-provider", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "test-key", "test-model", Duration.ofSeconds(5), Duration.ofMinutes(1),
                new ObjectMapper(), HttpClient.newHttpClient());

        var result = client.score(profile, candidate);

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().percent()).isEqualTo(82);
        assertThat(result.orElseThrow().provider()).isEqualTo("test-provider");
        assertThat(authorization.get()).isEqualTo("Bearer test-key");
        assertThat(requestBody.get()).contains("Example Show", "Low Show", "Murderbot", "9.0/10", "Science Fiction");
        assertThat(requestBody.get()).doesNotContain("DO_NOT_SEND");
    }
}
