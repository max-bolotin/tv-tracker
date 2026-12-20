package com.tvtracker.match;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Component
public class OpenAiCompatibleClient implements MatchScoreProvider {
    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleClient.class);
    private final String name;
    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final HttpClient http;
    private final ObjectMapper mapper;
    private volatile java.time.Instant cooldownUntil = java.time.Instant.EPOCH;
    private final Duration defaultCooldown;
    private final boolean logProviderResponses;

    @Autowired
    public OpenAiCompatibleClient(ObjectMapper mapper,
                                  @Value("${features.ai-match.provider-name:}") String name,
                                  @Value("${features.ai-match.base-url:}") String baseUrl,
                                  @Value("${features.ai-match.api-key:}") String apiKey,
                                  @Value("${features.ai-match.model:}") String model,
                                  @Value("${features.ai-match.timeout:PT20S}") Duration timeout,
                                  @Value("${features.ai-match.cooldown:PT10M}") Duration defaultCooldown,
                                  @Value("${features.ai-match.debug-logging:false}") boolean logProviderResponses) {
        this.name = name == null || name.isBlank() ? "openai-compatible" : name;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.defaultCooldown = defaultCooldown;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.logProviderResponses = logProviderResponses;
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http) {
        this.name = name;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.defaultCooldown = defaultCooldown;
        this.mapper = mapper;
        this.http = http;
        this.logProviderResponses = false;
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses) {
        this.name = name;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.defaultCooldown = defaultCooldown;
        this.mapper = mapper;
        this.http = http;
        this.logProviderResponses = logProviderResponses;
    }

    @Override public String name() { return name; }

    public boolean configured() {
        return apiKey != null && !apiKey.isBlank()
                && baseUrl != null && !baseUrl.isBlank()
                && model != null && !model.isBlank();
    }

    public boolean isCoolingDown(java.time.Instant now) {
        return cooldownUntil.isAfter(now);
    }

    @Override
    public Optional<LlmMatchResult> score(TasteProfile profile, MatchCandidate candidate) {
        if (!configured() || isCoolingDown(java.time.Instant.now())) return Optional.empty();
        try {
            String system = """
                    You estimate the probability that this user will enjoy an unseen title, using the supplied ratings and candidate metadata.
                    Return valid JSON only, exactly with this shape: {"percent":0-100,"confidence":"low|medium|high","reason":"text"}.
                    Calibrate the percentage as a genuine likelihood, not a generic midpoint. Compare several high- and low-rated examples.
                    Do not treat a title resemblance or a single shared signal as decisive. You may cautiously use reliable knowledge of the supplied title names, but do not invent facts.
                    Base the candidate comparison on genre and overview rather than cast.
                    If metadata is sparse, state the limitation and still give your best calibrated estimate instead of defaulting to 50.
                    The reason must be 2-3 concise sentences in second person, 30-45 words total, naming specific rated titles or evidence.
                    """;
            String user = prompt(profile, candidate);
            String body = mapper.writeValueAsString(java.util.Map.of(
                    "model", model,
                    "temperature", 0.3,
                    "max_tokens", 320,
                    "messages", List.of(
                            java.util.Map.of("role", "system", "content", system),
                            java.util.Map.of("role", "user", "content", user))));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl.endsWith("/") ? baseUrl + "chat/completions" : baseUrl + "/chat/completions"))
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            log.debug("Sending AI match request to provider={} model={}", name, model);
            if (logProviderResponses) log.info("AI match request started provider={} model={}", name, model);
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status == 429 || status >= 500) {
                cooldownUntil = java.time.Instant.now().plus(retryAfter(response, defaultCooldown));
                log.warn("AI match provider {} returned HTTP {}; cooling down", name, status);
                return Optional.empty();
            }
            if (status < 200 || status >= 300) {
                log.warn("AI match provider {} returned HTTP {}", name, status);
                return Optional.empty();
            }

            JsonNode root = mapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText(null);
            if (content == null) content = root.path("choices").path(0).path("text").asText(null);
            if (content == null) {
                log.warn("AI match provider {} returned no message content", name);
                return Optional.empty();
            }
            content = content.trim();
            if (content.startsWith("```")) {
                content = content.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim();
            }
            JsonNode parsed = mapper.readTree(content);
            int percent = parsed.path("percent").asInt(-1);
            if (percent < 0 || percent > 100) {
                log.warn("AI match provider {} returned an invalid score", name);
                return Optional.empty();
            }
            String confidence = parsed.path("confidence").asText("low").toLowerCase(Locale.ROOT);
            if (!List.of("low", "medium", "high").contains(confidence)) confidence = "low";
            String reason = parsed.path("reason").asText("This match reflects your rating pattern.");
            reason = reason.replace('\n', ' ').trim();
            if (reason.length() > 320) reason = reason.substring(0, 320).trim();
            if (logProviderResponses) {
                log.info("AI match response provider={} status={} percent={} confidence={} reason={}",
                        name, status, percent, confidence, reason);
            }
            return Optional.of(new LlmMatchResult(percent, confidence, reason, name));
        } catch (Exception e) {
            log.warn("AI match provider {} request failed ({})", name, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private Duration retryAfter(HttpResponse<String> response, Duration fallback) {
        try {
            String retry = response.headers().firstValue("Retry-After").orElse(null);
            if (retry != null) {
                if (retry.matches("\\d+")) return Duration.ofSeconds(Long.parseLong(retry));
                return Duration.between(java.time.Instant.now(), java.time.Instant.parse(retry));
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    String prompt(TasteProfile profile, MatchCandidate candidate) {
        List<TasteProfile.RatedTitle> rated = profile.ratedTitles();
        List<TasteProfile.RatedTitle> highest = rated.stream()
                .sorted(java.util.Comparator.comparingDouble(TasteProfile.RatedTitle::rating).reversed())
                .limit(15).toList();
        List<TasteProfile.RatedTitle> lowest = rated.stream()
                .sorted(java.util.Comparator.comparingDouble(TasteProfile.RatedTitle::rating))
                .limit(10).toList();
        String title = candidate.title() == null ? "Unknown title" : candidate.title();
        String genres = candidate.genres().isEmpty() ? "not available" : String.join(", ", candidate.genres());
        String overview = candidate.overview() == null ? "" : candidate.overview().substring(
                0, Math.min(300, candidate.overview().length()));
        return "The user rated " + profile.ratingCount() + " titles; their mean personal rating is "
                + String.format(Locale.ROOT, "%.1f", profile.meanRating()) + "/10.\n"
                + "Highest-rated examples (personal rating /10): " + formatTitles(highest) + "\n"
                + "Lowest-rated examples (personal rating /10): " + formatTitles(lowest) + "\n"
                + "Assess the candidate against the patterns across both lists. Ratings are the user's preferences; IMDb ratings are external context only.\n"
                + "Candidate: " + title + " (" + (candidate.year() == null ? "year unknown" : candidate.year())
                + "), media type: " + candidate.mediaType() + ", genres: " + genres
                + ", IMDb rating: " + (candidate.imdbRating() == null ? "not available" : candidate.imdbRating())
                + ", overview: " + overview;
    }

    private String formatTitles(List<TasteProfile.RatedTitle> titles) {
        return titles.stream().map(item -> {
            String title = item.title() == null || item.title().isBlank() ? "Untitled" : item.title();
            String year = item.year() == null ? "" : " (" + item.year() + ")";
            String imdb = item.imdbRating() == null ? "" : ", IMDb " + item.imdbRating();
            return title + year + " [" + item.mediaType() + ", rated " +
                    String.format(Locale.ROOT, "%.1f", item.rating()) + "/10" + imdb + "]";
        }).collect(java.util.stream.Collectors.joining("; "));
    }
}
