package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import com.tvtracker.controller.SseController;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.provider.MetadataService;
import com.tvtracker.provider.TmdbProvider;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MatchServiceJudgmentTest {
    @TempDir
    Path tempDir;
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void readsPreAnalysisCacheEntriesWithoutChangingTheirResult() throws Exception {
        String oldEntry = """
                {
                  "key":"user|tv|42|profile",
                  "userId":"user",
                  "showId":"tv:42",
                  "profileHash":"profile",
                  "result":{"percent":62,"verdict":"LIKELY_LIKE","confidence":"medium",
                    "reason":"Existing cached result.","source":"LLM","provider":"groq",
                    "cached":false,"computedAt":"2026-01-01T00:00:00Z"},
                  "expiresAt":"2026-02-01T00:00:00Z"
                }
                """;

        MatchCacheEntry entry = new ObjectMapper().readValue(oldEntry, MatchCacheEntry.class);

        assertThat(entry.result().percent()).isEqualTo(62);
        assertThat(entry.analysis()).isNull();
    }

    @Test
    void buildsStageBRequestFallsThroughProvidersBlendsAndCachesPrivateAnalysis() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        JsonStorageService showStorage = new JsonStorageService(
                tempDir.resolve("users").toString() + "\\", mapper, new SseController());
        List<TrackedShow> ratedShows = ratedShows();
        showStorage.saveAll("private-account-id", ratedShows);
        MovieStorageService movieStorage = new MovieStorageService(
                tempDir.resolve("users").toString() + "\\", "", mapper, new SseController());
        MetadataService metadata = mock(MetadataService.class);
        TrackedShow candidate = new TrackedShow();
        candidate.tmdbId = 42L;
        candidate.title = "Murderbot";
        candidate.firstAirYear = 2025;
        candidate.overview = "A security unit protects humans.";
        candidate.imdbRating = "8.0";
        candidate.matchGenres = new ArrayList<>(List.of("Science Fiction"));
        when(metadata.fetchDetails(eq(42L), isNull(), eq(false))).thenReturn(candidate);

        FakeProvider dossierProvider = new FakeProvider("groq",
                "{\"knowledge\":\"high\",\"one_line\":\"A neutral summary.\",\"tags\":[\"character-driven\",\"hard sci-fi ideas\",\"dark humor/satire\",\"serialized plot\",\"worldbuilding depth\",\"cerebral/philosophical\"]}");
        FakeProvider invalidJudgment = new FakeProvider("groq", "not-json");
        FakeProvider validJudgment = new FakeProvider("gemini", """
                {
                  "positive_drivers":[{"driver":"character focus","evidence":["Example One","Example Two"]}],
                  "negative_drivers":[],
                  "low_rated_causes":[{"title":"Example Three","cause":"slow pacing","confidence":"medium"}],
                  "candidate_hits":{"positive":[{"trait":"character-led","driver":"character focus"}],"negative":[],"neutral":[]},
                  "base_rate":62,
                  "counter_argument":"The premise may be too detached.",
                  "percent":75,
                  "confidence":"medium",
                  "reason":"You tend to favor character-led stories, as shown by Example One and Example Two. Example Three rated lower because its pacing was slow, while this title's available metadata does not establish that weakness; the estimate is promising but still uncertain."
                }
                """);
        MatchProviderChain chain = new MatchProviderChain(List.of(),
                List.of(dossierProvider), List.of(invalidJudgment, validJudgment));
        DossierService dossiers = new DossierService(showStorage, new TmdbProvider("", "", "", mapper),
                chain.dossierProviders(), mapper, clock, 1500, "test-dossier-v1");
        TasteProfileContextBuilder contextBuilder = new TasteProfileContextBuilder(
                dossiers, mapper, 7.0, 12, 8, 10, 5, 30, 5000);
        MatchScoreStorage matchCache = new MatchScoreStorage(
                tempDir.resolve("match-scores.json").toFile(), mapper, clock);
        MatchService service = service(showStorage, movieStorage, metadata, chain, matchCache, dossiers,
                contextBuilder, mapper, clock, "stage-b-test-v1");

        assertThat(service.reserveLlmCall("private-account-id", clock.instant())).isTrue();
        assertThat(service.reserveLlmCall("private-account-id", clock.instant())).isTrue();
        assertThat(service.reserveLlmCall("private-account-id", clock.instant())).isFalse();

        MatchScoreResult result = service.compute("private-account-id", 42, "tv", false);

        assertThat(result.percent()).isEqualTo(66);
        assertThat(result.source()).isEqualTo("LLM");
        assertThat(result.provider()).isEqualTo("gemini");
        assertThat(invalidJudgment.calls).isEqualTo(1);
        assertThat(validJudgment.calls).isEqualTo(1);
        assertThat(validJudgment.lastSystemPrompt).contains("rate it 7.0 or higher", "Ignore cast and actors");
        assertThat(validJudgment.lastUserMessage).contains("Murderbot", "Example One", "dossier:");
        assertThat(validJudgment.lastUserMessage).doesNotContain("private-account-id", "Cast Should Not Be Sent");

        MatchCacheEntry stored = matchCache.load().getFirst();
        assertThat(stored.analysis().positiveDrivers()).hasSize(1);
        assertThat(stored.analysis().lowRatedCauses()).hasSize(1);
        assertThat(stored.analysis().baseRate()).isEqualTo(62);
        assertThat(mapper.writeValueAsString(result)).doesNotContain("positiveDrivers", "counterArgument");
        assertThat(service.getCached("private-account-id", 42, "tv")).isPresent();

        MatchService changedPromptVersion = service(showStorage, movieStorage, metadata, chain, matchCache,
                dossiers, contextBuilder, mapper, clock, "stage-b-test-v2");
        assertThat(changedPromptVersion.getCached("private-account-id", 42, "tv")).isEmpty();
    }

    @Test
    void triesUsersProviderAfterBuiltInProvidersAndUsesItWhenValid() throws Exception {
        String judgment = """
                {"percent":72,"confidence":"medium","reason":"You enjoy thoughtful stories like Example One and Example Two, and this title appears to share those qualities."}
                """;
        MatchScoreResult result = computeWithUserProvider(200, completionResponse(judgment));

        assertThat(result.source()).isEqualTo("LLM");
        assertThat(result.provider()).isEqualTo("groq");
        assertThat(result.providerWarning()).isNull();
    }

    @Test
    void showsUsersProviderAuthenticationFailureWhenHeuristicIsUsed() throws Exception {
        MatchScoreResult result = computeWithUserProvider(401, "{\"error\":\"invalid key\"}");

        assertThat(result.source()).isEqualTo("HEURISTIC");
        assertThat(result.providerWarning()).contains("rejected the API key");
    }

    private MatchScoreResult computeWithUserProvider(int status, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();

        ObjectMapper mapper = new ObjectMapper();
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        JsonStorageService showStorage = new JsonStorageService(
                tempDir.resolve("users").toString() + "\\", mapper, new SseController());
        showStorage.saveAll("private-account-id", ratedShows());
        MovieStorageService movieStorage = new MovieStorageService(
                tempDir.resolve("users").toString() + "\\", "", mapper, new SseController());
        MetadataService metadata = mock(MetadataService.class);
        TrackedShow candidate = new TrackedShow();
        candidate.tmdbId = 42L;
        candidate.title = "Candidate";
        candidate.firstAirYear = 2025;
        candidate.overview = "A candidate overview.";
        candidate.imdbRating = "8.0";
        candidate.matchGenres = new ArrayList<>(List.of("Drama"));
        when(metadata.fetchDetails(eq(42L), isNull(), eq(false))).thenReturn(candidate);

        FakeProvider dossierProvider = new FakeProvider("groq", validDossier());
        FakeProvider invalidBuiltIn = new FakeProvider("gemini", "not-json");
        MatchProviderChain chain = new MatchProviderChain(List.of(),
                List.of(dossierProvider), List.of(invalidBuiltIn));
        DossierService dossiers = new DossierService(showStorage, new TmdbProvider("", "", "", mapper),
                chain.dossierProviders(), mapper, clock, 1500, "test-dossier-v1");
        TasteProfileContextBuilder contextBuilder = new TasteProfileContextBuilder(
                dossiers, mapper, 7.0, 12, 8, 10, 5, 30, 5000);
        MatchScoreStorage matchCache = new MatchScoreStorage(
                tempDir.resolve("custom-match-scores.json").toFile(), mapper, clock);
        UserAiProviderSettingsService userSettings = mock(UserAiProviderSettingsService.class);
        OpenAiCompatibleClient userClient = new OpenAiCompatibleClient("groq",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "secret-not-logged",
                "test-model", Duration.ofSeconds(2), Duration.ofSeconds(5), mapper,
                java.net.http.HttpClient.newHttpClient());
        when(userSettings.cacheFingerprint("private-account-id")).thenReturn("user-provider-v1");
        when(userSettings.providerFor("private-account-id")).thenReturn(Optional.of(userClient));
        when(userSettings.runtimeFailureMessage(userClient))
                .thenReturn("Groq rejected the API key or denied access.");
        MatchService service = new MatchService(showStorage, movieStorage, metadata, new TasteProfileService(),
                new HeuristicMatchScorer(1), chain, matchCache, dossiers, contextBuilder,
                new MatchJudgmentParser(mapper, 45), userSettings, clock, Duration.ofDays(30),
                Duration.ofSeconds(5), 10, 2, 0.6, 0.4, 7.0, 2500, 45, "test-prompt-v1", false);

        return service.compute("private-account-id", 42, "tv", false);
    }

    private static String completionResponse(String content) throws Exception {
        return new ObjectMapper().writeValueAsString(Map.of("choices", List.of(Map.of(
                "finish_reason", "stop", "message", Map.of("content", content))),
                "usage", Map.of("total_tokens", 100)));
    }

    private static String validDossier() {
        return """
                {"knowledge":"high","one_line":"A neutral summary.","tags":["character-driven","mystery-driven"],
                 "scales":{"pace":3,"darkness":3,"humor":2,"complexity":3,"worldbuilding":3,
                 "character_focus":4,"violence":2,"romance":1}}
                """;
    }

    private MatchService service(JsonStorageService showStorage, MovieStorageService movieStorage,
                                 MetadataService metadata, MatchProviderChain chain, MatchScoreStorage matchCache,
                                 DossierService dossiers, TasteProfileContextBuilder contextBuilder,
                                 ObjectMapper mapper, Clock clock, String promptVersion) {
        return new MatchService(showStorage, movieStorage, metadata, new TasteProfileService(),
                new HeuristicMatchScorer(1), chain, matchCache, dossiers, contextBuilder,
                new MatchJudgmentParser(mapper, 45),
                new UserAiProviderSettingsService(new UserAiProviderSettingsStorage(
                        tempDir.resolve("provider-settings").toString(), mapper), mapper),
                clock, Duration.ofDays(30), Duration.ofSeconds(5),
                10, 2, 0.6, 0.4, 7.0, 2500, 45, promptVersion, false);
    }

    private static List<TrackedShow> ratedShows() {
        List<TrackedShow> shows = new ArrayList<>();
        double[] ratings = {9.0, 8.0, 7.5, 6.5};
        String[] titles = {"Example One", "Example Two", "Example Three", "Example Four"};
        for (int index = 0; index < ratings.length; index++) {
            TrackedShow show = new TrackedShow();
            show.tmdbId = (long) index + 1;
            show.title = titles[index];
            show.firstAirYear = 2020 + index;
            show.personalRating = ratings[index];
            show.imdbRating = "7.0";
            shows.add(show);
        }
        return shows;
    }

    private static final class FakeProvider implements DossierTextProvider {
        private final String providerName;
        private final String response;
        private int calls;
        private String lastSystemPrompt;
        private String lastUserMessage;

        private FakeProvider(String providerName, String response) {
            this.providerName = providerName;
            this.response = response;
        }

        @Override public String name() { return providerName; }

        @Override
        public Optional<ProviderTextResponse> generateText(String systemPrompt, String userMessage,
                                                           int maxCompletionTokens) {
            calls++;
            lastSystemPrompt = systemPrompt;
            lastUserMessage = userMessage;
            return Optional.of(new ProviderTextResponse(providerName, response, 200, "stop", "total_tokens=100"));
        }
    }
}
