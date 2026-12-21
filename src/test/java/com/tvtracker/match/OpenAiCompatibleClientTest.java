package com.tvtracker.match;

import com.sun.net.httpserver.HttpServer;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiCompatibleClientTest {
    private HttpServer server;
    private Logger clientLogger;
    private ListAppender<ILoggingEvent> logAppender;
    private Level originalLogLevel;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
        if (clientLogger != null && logAppender != null) {
            clientLogger.detachAppender(logAppender);
            clientLogger.setLevel(originalLogLevel);
        }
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

    @Test
    void generatesRawDossierTextWithStagePromptsAndConfiguredTokenBudget() throws Exception {
        AtomicReference<String> requestBody = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8));
            respond(exchange, 200, validResponse(
                    "{\"knowledge\":\"medium\",\"one_line\":\"A concise summary.\"}", "stop"));
        });
        server.start();
        OpenAiCompatibleClient client = client("gemini", "gemini-test", 2500, Map.of());

        var result = client.generateText("Stage A system prompt", "Stage A title metadata", 1500);

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().content()).isEqualTo(
                "{\"knowledge\":\"medium\",\"one_line\":\"A concise summary.\"}");
        JsonNode request = new ObjectMapper().readTree(requestBody.get());
        assertThat(request.path("max_completion_tokens").asInt()).isEqualTo(1500);
        assertThat(request.path("messages").path(0).path("content").asText()).isEqualTo("Stage A system prompt");
        assertThat(request.path("messages").path(1).path("content").asText()).isEqualTo("Stage A title metadata");
    }

    @Test
    void groqGptOssRetriesTruncatedResponseWithDoubleCompletionBudget() throws Exception {
        List<String> requests = new ArrayList<>();
        AtomicInteger call = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8));
            String body = call.getAndIncrement() == 0
                    ? """
                      {"choices":[{"finish_reason":"length","message":{"content":""}}],
                       "usage":{"prompt_tokens":250,"completion_tokens":250,"completion_tokens_details":{"reasoning_tokens":248},"total_tokens":500}}
                      """
                    : validResponse("""
                      {"percent":81,"confidence":"high","reason":"Your ratings favor this kind of story."}
                      """, "stop");
            respond(exchange, 200, body);
        });
        server.start();
        attachLogCapture();
        OpenAiCompatibleClient client = client("groq", "openai/gpt-oss-20b", 2500, Map.of());

        var result = client.score(profile(), candidate());

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().percent()).isEqualTo(81);
        assertThat(requests).hasSize(2);
        assertThat(new ObjectMapper().readTree(requests.get(0)).path("max_completion_tokens").asInt()).isEqualTo(2500);
        assertThat(new ObjectMapper().readTree(requests.get(1)).path("max_completion_tokens").asInt()).isEqualTo(5000);
        assertThat(new ObjectMapper().readTree(requests.get(0)).path("reasoning_effort").asText()).isEqualTo("low");
        assertThat(logAppender.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .contains("finish_reason=length", "reasoning_tokens=248", "message.content.empty=true",
                        "rejection=TRUNCATED"));
        assertThat(logAppender.list).anySatisfy(event ->
                assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
        assertThat(logAppender.list).noneSatisfy(event ->
                assertThat(event.getFormattedMessage()).contains("raw response body"));
    }

    @Test
    void parsesFencedStringPercentClampsScoreAndTrimsLongReason() throws Exception {
        String fenced = """
                Here is the estimate:
                ```json
                {"percent":"104.6","confidence":"MeDiUm","reason":"You loved Example Show at 9.0. You disliked Low Show for its slow pace. Extra words follow here."}
                ```
                """;
        server = singleResponse(200, validResponse(fenced, "stop"));
        OpenAiCompatibleClient client = client("openai", "gpt-6-luna", 2500, Map.of(), 8);

        var result = client.score(profile(), candidate());

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().percent()).isEqualTo(100);
        assertThat(result.orElseThrow().confidence()).isEqualTo("medium");
        assertThat(result.orElseThrow().reason()).isEqualTo("You loved Example Show at 9.0.");
    }

    @Test
    void unauthorizedProviderIsSkippedAndLogsBadKeyOrAccess() throws Exception {
        server = singleResponse(401, "{\"error\":{\"message\":\"Unauthorized\"}}");
        attachLogCapture();
        OpenAiCompatibleClient client = client("groq", "openai/gpt-oss-20b", 2500, Map.of());

        var result = client.score(profile(), candidate());

        assertThat(result).isEmpty();
        assertThat(logAppender.list).anySatisfy(event ->
                assertThat(event.getFormattedMessage()).contains("bad key or no access"));
        assertThat(logAppender.list).anySatisfy(event ->
                assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
    }

    @Test
    void rateLimitCoolsProviderAndFallsBackToNextProvider() throws Exception {
        server = singleResponse(429, "{\"error\":{\"message\":\"rate limited\"}}",
                Map.of("Retry-After", "60"));
        OpenAiCompatibleClient limited = client("groq", "llama-model", 2500, Map.of());
        AtomicInteger fallbackCalls = new AtomicInteger();
        MatchScoreProvider fallback = new MatchScoreProvider() {
            @Override public String name() { return "fallback"; }
            @Override public java.util.Optional<LlmMatchResult> score(TasteProfile p, MatchCandidate c) {
                fallbackCalls.incrementAndGet();
                return java.util.Optional.of(new LlmMatchResult(72, "medium", "Fallback response.", name()));
            }
        };
        MatchProviderChain chain = new MatchProviderChain(List.of(limited, fallback));

        var result = chain.score(profile(), candidate());

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().provider()).isEqualTo("fallback");
        assertThat(fallbackCalls).hasValue(1);
        assertThat(limited.isCoolingDown(java.time.Instant.now())).isTrue();
        assertThat(limited.rateLimitResponseCount()).isEqualTo(1);
    }

    @Test
    void textGenerationCoolsDownOnRateLimitForJudgmentProviderFallback() throws Exception {
        server = singleResponse(429, "{\"error\":{\"message\":\"rate limited\"}}",
                Map.of("Retry-After", "60"));
        OpenAiCompatibleClient limited = client("groq", "llama-model", 2500, Map.of());

        var result = limited.generateText("system", "user", 2500);

        assertThat(result).isEmpty();
        assertThat(limited.isCoolingDown(java.time.Instant.now())).isTrue();
        assertThat(limited.rateLimitResponseCount()).isEqualTo(1);
    }

    private HttpServer singleResponse(int status, String body) throws Exception {
        return singleResponse(status, body, Map.of());
    }

    private HttpServer singleResponse(int status, String body, Map<String, String> headers) throws Exception {
        HttpServer responseServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        responseServer.createContext("/v1/chat/completions", exchange -> respond(exchange, status, body, headers));
        responseServer.start();
        return responseServer;
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body) throws java.io.IOException {
        respond(exchange, status, body, Map.of());
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body,
                         Map<String, String> headers) throws java.io.IOException {
        headers.forEach((key, value) -> exchange.getResponseHeaders().set(key, value));
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private OpenAiCompatibleClient client(String name, String model, int maxTokens,
                                          Map<String, Object> params) {
        return client(name, model, maxTokens, params, 45);
    }

    private OpenAiCompatibleClient client(String name, String model, int maxTokens,
                                          Map<String, Object> params, int maxWords) {
        return new OpenAiCompatibleClient(name,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "test-key", model, Duration.ofSeconds(5), Duration.ofMinutes(1),
                new ObjectMapper(), HttpClient.newHttpClient(), false,
                maxTokens, 5000, maxWords, params);
    }

    private TasteProfile profile() {
        return new TasteProfile(2, 7.5, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(new TasteProfile.RatedTitle("Example Show", "TV", 2021, 9.0, null, List.of()),
                        new TasteProfile.RatedTitle("Low Show", "TV", 2018, 6.0, null, List.of())));
    }

    private MatchCandidate candidate() {
        return new MatchCandidate(42, "tv", "Murderbot", 2025, List.of("Science Fiction"),
                List.of(), List.of(), List.of(), List.of(), "A security unit protects humans.", null);
    }

    private static String validResponse(String content, String finishReason) {
        try {
            return "{\"choices\":[{\"finish_reason\":\"" + finishReason
                    + "\",\"message\":{\"content\":" + new ObjectMapper().writeValueAsString(content)
                    + "}}],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,"
                    + "\"completion_tokens_details\":{\"reasoning_tokens\":5},\"total_tokens\":120}}";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void attachLogCapture() {
        clientLogger = (Logger) LoggerFactory.getLogger(OpenAiCompatibleClient.class);
        originalLogLevel = clientLogger.getLevel();
        clientLogger.setLevel(Level.DEBUG);
        logAppender = new ListAppender<>();
        logAppender.start();
        clientLogger.addAppender(logAppender);
    }
}
