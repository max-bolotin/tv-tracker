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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Component
public class OpenAiCompatibleClient implements MatchScoreProvider, DossierTextProvider {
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
    private final int maxCompletionTokens;
    private final int maxInputTokens;
    private final int maxReasonWords;
    private final Map<String, Object> extraRequestParams;
    private final java.util.concurrent.atomic.AtomicLong rateLimitResponseCount =
            new java.util.concurrent.atomic.AtomicLong();
    private volatile ProviderFailure lastFailure;

    @Autowired
    public OpenAiCompatibleClient(ObjectMapper mapper,
                                  @Value("${features.ai-match.provider-name:}") String name,
                                  @Value("${features.ai-match.base-url:}") String baseUrl,
                                  @Value("${features.ai-match.api-key:}") String apiKey,
                                  @Value("${features.ai-match.model:}") String model,
                                  @Value("${features.ai-match.timeout:PT20S}") Duration timeout,
                                  @Value("${features.ai-match.cooldown:PT10M}") Duration defaultCooldown,
                                  @Value("${features.ai-match.debug-logging:false}") boolean logProviderResponses,
                                  @Value("${features.ai-match.max-reason-words:45}") int maxReasonWords,
                                  @Value("${features.ai-match.max-completion-tokens:2500}") int maxCompletionTokens,
                                  @Value("${features.ai-match.max-input-tokens:5000}") int maxInputTokens,
                                  @Value("${features.ai-match.request-params:}") String extraRequestParams) {
        this.name = name == null || name.isBlank() ? "openai-compatible" : name;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.defaultCooldown = defaultCooldown;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
        this.logProviderResponses = logProviderResponses;
        this.maxReasonWords = maxReasonWords;
        this.maxCompletionTokens = maxCompletionTokens;
        this.maxInputTokens = maxInputTokens;
        this.extraRequestParams = parseRequestParams(extraRequestParams);
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http, false,
                2500, 5000, 45, Map.of());
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http,
                logProviderResponses, 2500, 5000, 45, Map.of());
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses,
                                  int maxCompletionTokens, int maxInputTokens, int maxReasonWords,
                                  String extraRequestParams) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http,
                logProviderResponses, maxCompletionTokens, maxInputTokens, maxReasonWords,
                parseRequestParams(extraRequestParams));
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses,
                                  int maxCompletionTokens, int maxInputTokens, int maxReasonWords,
                                  Map<String, Object> extraRequestParams) {
        this.name = name;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.defaultCooldown = defaultCooldown;
        this.mapper = mapper;
        this.http = http;
        this.logProviderResponses = logProviderResponses;
        this.maxCompletionTokens = maxCompletionTokens;
        this.maxInputTokens = maxInputTokens;
        this.maxReasonWords = maxReasonWords;
        this.extraRequestParams = extraRequestParams == null ? Map.of() : Map.copyOf(extraRequestParams);
    }

    @Override public String name() { return name; }

    @Override public long rateLimitResponseCount() { return rateLimitResponseCount.get(); }

    public ProviderFailure lastFailure() { return lastFailure; }

    @Override
    public int completionTokenBudget(int requested) {
        return Math.min(requested, maxCompletionTokens);
    }

    @Override
    public Optional<ProviderTextResponse> generateText(String systemPrompt, String userMessage, int outputTokens) {
        lastFailure = null;
        if (!configured()) {
            lastFailure = new ProviderFailure(0, "NOT_CONFIGURED");
            return Optional.empty();
        }
        if (isCoolingDown(java.time.Instant.now())) {
            lastFailure = new ProviderFailure(429, "COOLDOWN");
            return Optional.empty();
        }
        try {
            boolean groqGptOss = isGroqGptOss();
            int budget = outputTokens;
            int maxAttempts = groqGptOss ? 2 : 1;
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl.endsWith("/") ? baseUrl + "chat/completions" : baseUrl + "/chat/completions"))
                        .timeout(timeout)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                requestBody(systemPrompt, userMessage, budget, groqGptOss)))
                        .build();

                HttpResponse<String> response;
                try {
                    response = http.send(request, HttpResponse.BodyHandlers.ofString());
                } catch (java.net.http.HttpTimeoutException e) {
                    cooldownUntil = java.time.Instant.now().plus(defaultCooldown);
                    lastFailure = new ProviderFailure(0, "TIMEOUT");
                    log.debug("AI match provider {} timed out; cooling down", name);
                    return Optional.empty();
                }

                int status = response.statusCode();
                String rawBody = response.body() == null ? "" : response.body();
                logRawResponse(rawBody);
                if (status == 401 || status == 403) {
                    lastFailure = new ProviderFailure(status, "AUTHENTICATION");
                    log.debug("AI match provider {} returned HTTP {}; bad key or no access", name, status);
                    return Optional.empty();
                }
                if (status == 413 || status == 429 || status >= 500) {
                    if (status == 429) rateLimitResponseCount.incrementAndGet();
                    lastFailure = new ProviderFailure(status, failureCode(rawBody, status));
                    cooldownUntil = java.time.Instant.now().plus(retryAfter(response, defaultCooldown));
                    log.debug("AI match provider {} returned HTTP {}; cooling down", name, status);
                    return Optional.empty();
                }
                if (status < 200 || status >= 300) {
                    lastFailure = new ProviderFailure(status, "HTTP_ERROR");
                    log.debug("AI match provider {} returned HTTP {}", name, status);
                    return Optional.empty();
                }

                JsonNode root;
                try {
                    root = mapper.readTree(rawBody);
                } catch (Exception e) {
                    lastFailure = new ProviderFailure(status, "INVALID_RESPONSE");
                    logRejected(status, "unknown", "usage unavailable", "", "JSON_PARSE");
                    return Optional.empty();
                }
                if (root == null || !root.isObject()) {
                    lastFailure = new ProviderFailure(status, "INVALID_RESPONSE");
                    logRejected(status, "unknown", "usage unavailable", "", "JSON_PARSE");
                    return Optional.empty();
                }
                String finishReason = root.path("choices").path(0).path("finish_reason").asText("unknown");
                String usage = usageSummary(root.path("usage"));
                JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
                if (contentNode.isMissingNode() || contentNode.isNull()) {
                    contentNode = root.path("choices").path(0).path("text");
                }
                String content = contentNode.isString() ? contentNode.asText() : "";
                boolean emptyContent = content.isBlank();
                boolean truncated = "length".equalsIgnoreCase(finishReason)
                        || (groqGptOss && emptyContent);
                if ("length".equalsIgnoreCase(finishReason) || emptyContent) {
                    lastFailure = new ProviderFailure(status,
                            "length".equalsIgnoreCase(finishReason) ? "TRUNCATED" : "EMPTY_CONTENT");
                    logRejected(status, finishReason, usage, content,
                            truncated ? "TRUNCATED" : "EMPTY_CONTENT");
                    if (truncated && groqGptOss && attempt == 0) {
                        budget = Math.multiplyExact(budget, 2);
                        continue;
                    }
                    return Optional.empty();
                }
                log.debug("AI match provider={} status={} finish_reason={} total_tokens={}",
                        name, status, finishReason, tokenValue(root.path("usage").path("total_tokens")));
                lastFailure = null;
                return Optional.of(new ProviderTextResponse(name, content, status, finishReason, usage));
            }
            return Optional.empty();
        } catch (Exception e) {
            lastFailure = new ProviderFailure(0, "REQUEST_FAILED");
            log.debug("AI match provider {} request failed ({})", name, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public boolean configured() {
        return apiKey != null && !apiKey.isBlank()
                && baseUrl != null && !baseUrl.isBlank()
                && model != null && !model.isBlank();
    }

    public boolean isCoolingDown(java.time.Instant now) {
        return cooldownUntil.isAfter(now);
    }

    @Override
    public boolean available(java.time.Instant now) {
        return configured() && !isCoolingDown(now);
    }

    public int maxInputTokens() {
        return maxInputTokens;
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
            boolean groqGptOss = isGroqGptOss();
            int budget = maxCompletionTokens;
            int maxAttempts = groqGptOss ? 2 : 1;
            for (int attempt = 0; attempt < maxAttempts; attempt++) {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl.endsWith("/") ? baseUrl + "chat/completions" : baseUrl + "/chat/completions"))
                        .timeout(timeout)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(requestBody(system, user, budget, groqGptOss)))
                        .build();
                log.debug("Sending AI match request to provider={} model={} max_completion_tokens={}",
                        name, model, budget);
                if (logProviderResponses) {
                    log.debug("AI match request started provider={} model={} max_completion_tokens={}",
                            name, model, budget);
                }

                HttpResponse<String> response;
                try {
                    response = http.send(request, HttpResponse.BodyHandlers.ofString());
                } catch (java.net.http.HttpTimeoutException e) {
                    cooldownUntil = java.time.Instant.now().plus(defaultCooldown);
                    log.debug("AI match provider {} timed out; cooling down", name);
                    return Optional.empty();
                }

                int status = response.statusCode();
                String rawBody = response.body() == null ? "" : response.body();
                logRawResponse(rawBody);
                if (status == 401 || status == 403) {
                    log.debug("AI match provider {} returned HTTP {}; bad key or no access", name, status);
                    return Optional.empty();
                }
                if (status == 413 || status == 429 || status >= 500) {
                    if (status == 429) rateLimitResponseCount.incrementAndGet();
                    cooldownUntil = java.time.Instant.now().plus(retryAfter(response, defaultCooldown));
                    log.debug("AI match provider {} returned HTTP {}; cooling down", name, status);
                    return Optional.empty();
                }
                if (status < 200 || status >= 300) {
                    log.debug("AI match provider {} returned HTTP {}", name, status);
                    return Optional.empty();
                }

                JsonNode root;
                try {
                    root = mapper.readTree(rawBody);
                } catch (Exception e) {
                    logRejected(status, "unknown", "usage unavailable", "", "JSON_PARSE");
                    return Optional.empty();
                }
                if (root == null || !root.isObject()) {
                    logRejected(status, "unknown", "usage unavailable", "", "JSON_PARSE");
                    return Optional.empty();
                }

                String finishReason = root.path("choices").path(0).path("finish_reason").asText("unknown");
                String usage = usageSummary(root.path("usage"));
                JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
                if (contentNode.isMissingNode() || contentNode.isNull()) {
                    contentNode = root.path("choices").path(0).path("text");
                }
                String content = contentNode.isString() ? contentNode.asText() : "";
                boolean emptyContent = content.isBlank();
                boolean truncated = "length".equalsIgnoreCase(finishReason)
                        || (groqGptOss && emptyContent);
                if ("length".equalsIgnoreCase(finishReason) || emptyContent) {
                    logRejected(status, finishReason, usage, content,
                            truncated ? "TRUNCATED" : "EMPTY_CONTENT");
                    if (truncated && groqGptOss && attempt == 0) {
                        budget = Math.multiplyExact(budget, 2);
                        continue;
                    }
                    return Optional.empty();
                }

                String json = LlmResponseParsing.firstBalancedObject(content);
                if (json == null) {
                    logRejected(status, finishReason, usage, content, "JSON_PARSE");
                    return Optional.empty();
                }
                JsonNode parsed;
                try {
                    parsed = mapper.readTree(json);
                } catch (Exception e) {
                    logRejected(status, finishReason, usage, content, "JSON_PARSE");
                    return Optional.empty();
                }
                if (parsed == null || !parsed.isObject()) {
                    logRejected(status, finishReason, usage, content, "JSON_PARSE");
                    return Optional.empty();
                }

                Integer percent = LlmResponseParsing.parsePercent(parsed.path("percent"));
                JsonNode reasonNode = parsed.path("reason");
                String reason = reasonNode.isString() ? reasonNode.asText().trim() : "";
                if (percent == null || reason.isEmpty()) {
                    logRejected(status, finishReason, usage, content, "MISSING_FIELD");
                    return Optional.empty();
                }

                String confidence = LlmResponseParsing.confidence(parsed.path("confidence"));
                reason = LlmResponseParsing.trimReason(name, reason, maxReasonWords);
                log.debug("AI match provider={} status={} finish_reason={} total_tokens={}",
                        name, status, finishReason, tokenValue(root.path("usage").path("total_tokens")));
                return Optional.of(new LlmMatchResult(percent, confidence, reason, name));
            }
            return Optional.empty();
        } catch (Exception e) {
            log.debug("AI match provider {} request failed ({})", name, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private String requestBody(String system, String user, int budget, boolean groqGptOss)
            throws tools.jackson.core.JacksonException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0.3);
        body.put("max_completion_tokens", budget);
        body.put("messages", List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", user)));
        extraRequestParams.forEach((key, value) -> {
            if (!List.of("model", "messages", "max_completion_tokens").contains(key)) {
                body.put(key, value);
            }
        });
        if (groqGptOss && !extraRequestParams.containsKey("reasoning_effort")) {
            body.put("reasoning_effort", "low");
        }
        return mapper.writeValueAsString(body);
    }

    private boolean isGroqGptOss() {
        return "groq".equalsIgnoreCase(name) && model != null
                && model.toLowerCase(Locale.ROOT).contains("gpt-oss");
    }

    private void logRejected(int status, String finishReason, String usage, String content, String reason) {
        String preview = content == null ? "" : content.substring(0, Math.min(200, content.length()))
                .replace('\r', ' ').replace('\n', ' ');
        log.debug("AI match provider={} status={} finish_reason={} usage={} message.content.empty={} "
                        + "content.preview={} rejection={}",
                name, status, finishReason, usage, content == null || content.isBlank(), preview, reason);
    }

    private void logRawResponse(String rawBody) {
        if (logProviderResponses) {
            log.debug("AI match provider={} raw response body={}", name, rawBody);
        }
    }

    private static String usageSummary(JsonNode usage) {
        return "prompt_tokens=" + tokenValue(usage.path("prompt_tokens"))
                + ",completion_tokens=" + tokenValue(usage.path("completion_tokens"))
                + ",reasoning_tokens=" + tokenValue(usage.path("completion_tokens_details").path("reasoning_tokens"))
                + ",total_tokens=" + tokenValue(usage.path("total_tokens"));
    }

    private static String tokenValue(JsonNode value) {
        return value == null || value.isMissingNode() || value.isNull() ? "n/a" : value.asText();
    }

    public record ProviderFailure(int httpStatus, String code) {}

    private String failureCode(String rawBody, int status) {
        if (status != 429) return "PROVIDER_REJECTED";
        try {
            JsonNode error = mapper.readTree(rawBody).path("error");
            String code = error.path("code").asText("").toLowerCase(Locale.ROOT);
            String message = error.path("message").asText("").toLowerCase(Locale.ROOT);
            if (code.contains("insufficient_quota") || code.contains("credit_balance_exhausted")
                    || message.contains("no credits remaining")) return "INSUFFICIENT_QUOTA";
        } catch (Exception ignored) {
            return "RATE_LIMITED";
        }
        return "RATE_LIMITED";
    }

    private static Map<String, Object> parseRequestParams(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            JsonNode node = new ObjectMapper().readTree(json);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("AI match request params must be a JSON object");
            }
            Map<String, Object> params = new LinkedHashMap<>();
            node.properties().forEach(entry -> params.put(entry.getKey(), entry.getValue().isString()
                    ? entry.getValue().asText() : entry.getValue().isNumber()
                    ? entry.getValue().numberValue() : entry.getValue().isBoolean()
                    ? entry.getValue().asBoolean() : entry.getValue()));
            return Map.copyOf(params);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid AI match request-params JSON", e);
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
