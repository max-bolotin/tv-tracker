package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class UserAiProviderSettingsService {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration PROVIDER_COOLDOWN = Duration.ofMinutes(10);
    private static final int MAX_ACTIVE_CLIENTS = 256;
    private static final HttpClient SHARED_HTTP_CLIENT = HttpClient.newHttpClient();
    private static final Map<String, ProviderOption> PROVIDERS = providerCatalog();

    private final UserAiProviderSettingsStorage storage;
    private final ObjectMapper mapper;
    private final Environment environment;
    private final Map<String, ActiveClient> activeClients = new LinkedHashMap<>(16, 0.75f, true);

    public UserAiProviderSettingsService(UserAiProviderSettingsStorage storage, ObjectMapper mapper) {
        this(storage, mapper, new StandardEnvironment());
    }

    @Autowired
    public UserAiProviderSettingsService(UserAiProviderSettingsStorage storage, ObjectMapper mapper,
                                         Environment environment) {
        this.storage = storage;
        this.mapper = mapper;
        this.environment = environment;
    }

    public List<ProviderOption> providers() {
        return List.copyOf(PROVIDERS.values());
    }

    public SettingsView get(String userId) throws java.io.IOException {
        return storage.load(userId).map(UserAiProviderSettingsService::view)
                .orElseGet(SettingsView::empty);
    }

    public SaveResult saveAndTest(String userId, SaveRequest request) throws java.io.IOException {
        if (request == null) throw new IllegalArgumentException("Provider settings are required");
        String providerId = request.provider() == null ? "" : request.provider().trim().toLowerCase();
        ProviderOption provider = PROVIDERS.get(providerId);
        if (provider == null) throw new IllegalArgumentException("Choose a supported AI provider");
        String model = request.model() == null ? "" : request.model().trim();
        if (model.isBlank()) throw new IllegalArgumentException("Enter a model name");

        StoredAiProviderSettings previous = storage.load(userId).orElse(null);
        String apiKey = request.apiKey() == null ? "" : request.apiKey().trim();
        if (apiKey.isBlank() && previous != null && providerId.equals(previous.provider())) {
            apiKey = decode(previous.encodedApiKey());
        }
        if (apiKey.isBlank()) throw new IllegalArgumentException("Enter an API key for this provider");

        OpenAiCompatibleClient client = createClient(providerId, provider.baseUrl(), apiKey, model);
        Optional<ProviderTextResponse> testResponse =
                client.generateText("Reply with exactly OK.", "Connection test. Reply with exactly OK.", 128);
        boolean valid = testResponse.isPresent();
        String message = valid ? "Connection successful."
                : failureMessage(provider.label(), client.lastFailure());
        StoredAiProviderSettings saved = new StoredAiProviderSettings(providerId, model, encode(apiKey),
                valid, message, Instant.now());
        storage.save(userId, saved);
        removeActiveClient(userId);
        return new SaveResult(view(saved), valid, message);
    }

    public void clear(String userId) throws java.io.IOException {
        storage.delete(userId);
        removeActiveClient(userId);
    }

    public Optional<OpenAiCompatibleClient> providerFor(String userId) throws java.io.IOException {
        Optional<StoredAiProviderSettings> optional = storage.load(userId);
        if (optional.isEmpty()) return Optional.empty();
        StoredAiProviderSettings settings = optional.get();
        ProviderOption provider = PROVIDERS.get(settings.provider());
        if (provider == null) return Optional.empty();
        String cacheKey = settings.provider() + "|" + settings.model() + "|" + settings.encodedApiKey();
        synchronized (activeClients) {
            ActiveClient active = activeClients.get(userId);
            if (active == null || !active.cacheKey().equals(cacheKey)) {
                active = new ActiveClient(cacheKey, createClient(settings.provider(), provider.baseUrl(),
                        decode(settings.encodedApiKey()), settings.model()));
                activeClients.put(userId, active);
                if (activeClients.size() > MAX_ACTIVE_CLIENTS) {
                    String eldest = activeClients.keySet().iterator().next();
                    activeClients.remove(eldest);
                }
            }
            return Optional.of(active.client());
        }
    }

    private void removeActiveClient(String userId) {
        synchronized (activeClients) {
            activeClients.remove(userId);
        }
    }

    public String runtimeFailureMessage(OpenAiCompatibleClient client) {
        ProviderOption provider = PROVIDERS.get(client.name());
        String label = provider == null ? "Your provider" : provider.label();
        return failureMessage(label, client.lastFailure());
    }

    public String cacheFingerprint(String userId) throws java.io.IOException {
        Optional<StoredAiProviderSettings> settings = storage.load(userId);
        if (settings.isEmpty()) return "no-user-provider";
        try {
            byte[] bytes = mapper.writeValueAsBytes(settings.get());
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes)).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("Could not fingerprint user provider settings", e);
        }
    }

    private OpenAiCompatibleClient createClient(String name, String baseUrl, String apiKey, String model) {
        return new OpenAiCompatibleClient(name, baseUrl, apiKey, model, REQUEST_TIMEOUT, PROVIDER_COOLDOWN,
                mapper, SHARED_HTTP_CLIENT, false, 2500, 5000, 60, Map.of(),
                7500, Duration.ofMinutes(2), environment.getProperty(
                "features.ai-match." + name + ".temperature", defaultTemperature(name)));
    }

    private static String defaultTemperature(String provider) {
        return switch (provider) {
            case "groq", "gemini", "openrouter" -> "0.3";
            default -> "";
        };
    }

    private static SettingsView view(StoredAiProviderSettings settings) {
        return new SettingsView(settings.provider(), settings.model(), true,
                settings.lastTestValid(), settings.lastTestMessage(), settings.lastTestedAt());
    }

    private static String failureMessage(String provider, OpenAiCompatibleClient.ProviderFailure failure) {
        if (failure == null) return provider + " did not return a usable response.";
        if ("AUTHENTICATION".equals(failure.code())) {
            return provider + " rejected the API key or denied access. Check the key and account permissions.";
        }
        if ("COOLDOWN".equals(failure.code()) || failure.httpStatus() == 429) {
            if ("INSUFFICIENT_QUOTA".equals(failure.code())) {
                return provider + " has no available credits or quota. Check its billing settings.";
            }
            return provider + " rate-limited the test request. Wait and try again.";
        }
        if (failure.httpStatus() == 400 || failure.httpStatus() == 404) {
            return provider + " rejected the model or request. Check the model name.";
        }
        if ("TIMEOUT".equals(failure.code())) return provider + " did not respond before the timeout.";
        return provider + " could not complete the test request.";
    }

    private static String encode(String key) {
        return Base64.getEncoder().encodeToString(key.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String encoded) {
        try {
            return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Stored provider key is unreadable", e);
        }
    }

    private static Map<String, ProviderOption> providerCatalog() {
        Map<String, ProviderOption> providers = new LinkedHashMap<>();
        add(providers, "openai", "OpenAI", "https://api.openai.com/v1");
        add(providers, "gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai");
        add(providers, "groq", "Groq", "https://api.groq.com/openai/v1");
        add(providers, "openrouter", "OpenRouter", "https://openrouter.ai/api/v1");
        add(providers, "mistral", "Mistral AI", "https://api.mistral.ai/v1");
        add(providers, "deepseek", "DeepSeek", "https://api.deepseek.com/v1");
        add(providers, "xai", "xAI", "https://api.x.ai/v1");
        add(providers, "together", "Together AI", "https://api.together.xyz/v1");
        add(providers, "fireworks", "Fireworks AI", "https://api.fireworks.ai/inference/v1");
        add(providers, "cerebras", "Cerebras", "https://api.cerebras.ai/v1");
        return java.util.Collections.unmodifiableMap(providers);
    }

    private static void add(Map<String, ProviderOption> providers, String id, String label, String baseUrl) {
        providers.put(id, new ProviderOption(id, label, baseUrl));
    }

    public record ProviderOption(String id, String label, String baseUrl) {}

    public record SettingsView(String provider, String model, boolean apiKeyConfigured,
                               Boolean lastTestValid, String lastTestMessage, Instant lastTestedAt) {
        static SettingsView empty() {
            return new SettingsView(null, null, false, null, null, null);
        }
    }

    public record SaveRequest(String provider, String model, String apiKey) {}

    public record SaveResult(SettingsView settings, boolean valid, String message) {}

    private record ActiveClient(String cacheKey, OpenAiCompatibleClient client) {}
}
