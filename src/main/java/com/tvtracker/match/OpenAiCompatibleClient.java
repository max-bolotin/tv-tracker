package com.tvtracker.match;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public class OpenAiCompatibleClient implements DossierTextProvider {
    private static final Duration MAX_RETRY_AFTER = Duration.ofMinutes(10);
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
    private final Duration rateLimitCooldown;
    private final boolean logProviderResponses;
    private final int maxCompletionTokens;
    private final int maxInputTokens;
    private final Map<String, Object> extraRequestParams;
    private final int maxTotalTokens;
    private final Double temperature;
    private final java.util.concurrent.atomic.AtomicLong rateLimitResponseCount =
            new java.util.concurrent.atomic.AtomicLong();
    private volatile ProviderFailure lastFailure;

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http, false,
                2500, 5000, 60, Map.of());
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http,
                logProviderResponses, 2500, 5000, 60, Map.of());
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
                                  String extraRequestParams, int maxTotalTokens,
                                  Duration rateLimitCooldown) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http, logProviderResponses,
                maxCompletionTokens, maxInputTokens, maxReasonWords, parseRequestParams(extraRequestParams),
                maxTotalTokens, rateLimitCooldown);
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses,
                                  int maxCompletionTokens, int maxInputTokens, int maxReasonWords,
                                  String extraRequestParams, int maxTotalTokens,
                                  Duration rateLimitCooldown, String temperature) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http, logProviderResponses,
                maxCompletionTokens, maxInputTokens, maxReasonWords, parseRequestParams(extraRequestParams),
                maxTotalTokens, rateLimitCooldown, temperature);
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses,
                                  int maxCompletionTokens, int maxInputTokens, int maxReasonWords,
                                  Map<String, Object> extraRequestParams) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http, logProviderResponses,
                maxCompletionTokens, maxInputTokens, maxReasonWords, extraRequestParams,
                7500, Duration.ofMinutes(2));
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses,
                                  int maxCompletionTokens, int maxInputTokens, int maxReasonWords,
                                  Map<String, Object> extraRequestParams, int maxTotalTokens,
                                  Duration rateLimitCooldown) {
        this(name, baseUrl, apiKey, model, timeout, defaultCooldown, mapper, http, logProviderResponses,
                maxCompletionTokens, maxInputTokens, maxReasonWords, extraRequestParams,
                maxTotalTokens, rateLimitCooldown, "");
    }

    public OpenAiCompatibleClient(String name, String baseUrl, String apiKey, String model,
                                  Duration timeout, Duration defaultCooldown, ObjectMapper mapper,
                                  HttpClient http, boolean logProviderResponses,
                                  int maxCompletionTokens, int maxInputTokens, int maxReasonWords,
                                  Map<String, Object> extraRequestParams, int maxTotalTokens,
                                  Duration rateLimitCooldown, String temperature) {
        this.name = name;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.timeout = timeout;
        this.defaultCooldown = defaultCooldown;
        this.rateLimitCooldown = rateLimitCooldown;
        this.mapper = mapper;
        this.http = http;
        this.logProviderResponses = logProviderResponses;
        this.maxCompletionTokens = maxCompletionTokens;
        this.maxInputTokens = maxInputTokens;
        this.extraRequestParams = extraRequestParams == null ? Map.of() : Map.copyOf(extraRequestParams);
        this.maxTotalTokens = maxTotalTokens;
        this.temperature = parseTemperature(temperature);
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
            if (logProviderResponses) {
                log.debug("AI match provider={} request prompts system={} user={}", name, systemPrompt, userMessage);
            }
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
                    log.warn("AI match provider {} returned HTTP {}; bad key or no access", name, status);
                    return Optional.empty();
                }
                if (status == 413) {
                    lastFailure = new ProviderFailure(status, failureCode(rawBody, status));
                    log.warn("AI match provider {} returned HTTP 413; skipping provider for this request", name);
                    return Optional.empty();
                }
                if (status == 429 || status >= 500) {
                    if (status == 429) rateLimitResponseCount.incrementAndGet();
                    lastFailure = new ProviderFailure(status, failureCode(rawBody, status));
                    Duration fallback = status == 429 ? rateLimitCooldown : defaultCooldown;
                    cooldownUntil = java.time.Instant.now().plus(retryAfter(response, fallback));
                    log.warn("AI match provider {} returned HTTP {}; cooling down", name, status);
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
                    logRejected(status, "unknown", "usage unavailable", "JSON_PARSE");
                    return Optional.empty();
                }
                if (root == null || !root.isObject()) {
                    lastFailure = new ProviderFailure(status, "INVALID_RESPONSE");
                    logRejected(status, "unknown", "usage unavailable", "JSON_PARSE");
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
                    logRejected(status, finishReason, usage,
                            truncated ? "TRUNCATED" : "EMPTY_CONTENT");
                    if (truncated && groqGptOss && attempt == 0) {
                        int retryBudget = Math.multiplyExact(budget, 2);
                        if (estimatedInputTokens(systemPrompt, userMessage) + (long) retryBudget <= maxTotalTokens) {
                            budget = retryBudget;
                            continue;
                        }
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

    private String requestBody(String system, String user, int budget, boolean groqGptOss)
            throws tools.jackson.core.JacksonException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        if (temperature != null) body.put("temperature", temperature);
        body.put("max_completion_tokens", budget);
        body.put("messages", List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", user)));
        extraRequestParams.forEach((key, value) -> {
            if (!List.of("model", "messages", "max_completion_tokens", "temperature").contains(key)) {
                body.put(key, value);
            }
        });
        if (groqGptOss && !extraRequestParams.containsKey("reasoning_effort")) {
            body.put("reasoning_effort", "low");
        }
        return mapper.writeValueAsString(body);
    }

    private static Double parseTemperature(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Double.valueOf(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("AI match provider temperature must be numeric", e);
        }
    }

    private boolean isGroqGptOss() {
        return "groq".equalsIgnoreCase(name) && model != null
                && model.toLowerCase(Locale.ROOT).contains("gpt-oss");
    }

    private void logRejected(int status, String finishReason, String usage, String reason) {
        log.warn("AI match provider={} status={} finish_reason={} usage={} rejection={}",
                name, status, finishReason, usage, reason);
    }

    private void logRawResponse(String rawBody) {
        if (logProviderResponses) {
            log.debug("AI match provider={} raw response body={}", name, rawBody);
        }
    }

    private static int estimatedInputTokens(String system, String user) {
        return (int) Math.ceil((system.length() + user.length()) / 4.0);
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
                Duration requested = retry.matches("\\d+")
                        ? Duration.ofSeconds(Long.parseLong(retry))
                        : Duration.between(java.time.Instant.now(), java.time.Instant.parse(retry));
                if (requested.isZero() || requested.isNegative()) return fallback;
                return requested.compareTo(MAX_RETRY_AFTER) > 0 ? MAX_RETRY_AFTER : requested;
            }
        } catch (Exception ignored) {}
        return fallback;
    }

}
