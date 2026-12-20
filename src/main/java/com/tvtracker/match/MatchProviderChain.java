package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Service
public class MatchProviderChain {
    private static final Logger log = LoggerFactory.getLogger(MatchProviderChain.class);
    private final List<MatchScoreProvider> providers;

    @Autowired
    public MatchProviderChain(ObjectMapper mapper,
                              @Value("${features.ai-match.providers:groq,gemini,openai,openrouter}") String providerOrder,
                              @Value("${features.ai-match.provider-cooldown:PT10M}") Duration defaultCooldown,
                              @Value("${features.ai-match.debug-logging:false}") boolean debugLogging,
                              @Value("${features.ai-match.groq.base-url:${GROQ_BASE_URL:}}") String groqUrl,
                              @Value("${features.ai-match.groq.api-key:${GROQ_API_KEY:}}") String groqKey,
                              @Value("${features.ai-match.groq.model:${GROQ_MODEL:}}") String groqModel,
                              @Value("${features.ai-match.groq.timeout:PT20S}") Duration groqTimeout,
                              @Value("${features.ai-match.gemini.base-url:${GEMINI_BASE_URL:}}") String geminiUrl,
                              @Value("${features.ai-match.gemini.api-key:${GEMINI_API_KEY:}}") String geminiKey,
                              @Value("${features.ai-match.gemini.model:${GEMINI_MODEL:}}") String geminiModel,
                              @Value("${features.ai-match.gemini.timeout:PT20S}") Duration geminiTimeout,
                              @Value("${features.ai-match.openrouter.base-url:${OPENROUTER_BASE_URL:}}") String openRouterUrl,
                              @Value("${features.ai-match.openrouter.api-key:${OPENROUTER_API_KEY:}}") String openRouterKey,
                              @Value("${features.ai-match.openrouter.model:${OPENROUTER_MODEL:}}") String openRouterModel,
                              @Value("${features.ai-match.openrouter.timeout:PT20S}") Duration openRouterTimeout,
                              @Value("${features.ai-match.openai.base-url:${OPENAI_BASE_URL:https://api.openai.com/v1}}") String openAiUrl,
                              @Value("${features.ai-match.openai.api-key:${OPENAI_API_KEY:}}") String openAiKey,
                              @Value("${features.ai-match.openai.model:${OPENAI_MODEL:}}") String openAiModel,
                              @Value("${features.ai-match.openai.timeout:PT20S}") Duration openAiTimeout) {
        java.util.Map<String, OpenAiCompatibleClient> available = new java.util.LinkedHashMap<>();
        available.put("groq", new OpenAiCompatibleClient("groq", groqUrl, groqKey, groqModel,
                groqTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(groqTimeout).build(), debugLogging));
        available.put("gemini", new OpenAiCompatibleClient("gemini", geminiUrl, geminiKey, geminiModel,
                geminiTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(geminiTimeout).build(), debugLogging));
        available.put("openai", new OpenAiCompatibleClient("openai", openAiUrl, openAiKey, openAiModel,
                openAiTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(openAiTimeout).build(), debugLogging));
        available.put("openrouter", new OpenAiCompatibleClient("openrouter", openRouterUrl, openRouterKey, openRouterModel,
                openRouterTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(openRouterTimeout).build(), debugLogging));
        this.providers = new ArrayList<>();
        for (String name : providerOrder.split(",")) {
            OpenAiCompatibleClient provider = available.get(name.trim().toLowerCase(java.util.Locale.ROOT));
            if (provider != null && provider.configured()) providers.add(provider);
        }
        List<String> configuredNames = providers.stream().map(MatchScoreProvider::name).toList();
        log.info("AI match providers configured: {}", configuredNames);
        if (providers.isEmpty()) {
            log.warn("No AI match providers are configured; matches will use the heuristic scorer. "
                    + "Set a provider API key and model environment variable to enable AI requests.");
        }
    }

    public MatchProviderChain(List<MatchScoreProvider> providers) {
        this.providers = providers == null ? List.of() : List.copyOf(providers);
    }

    public java.util.Optional<MatchScoreProvider.LlmMatchResult> score(TasteProfile profile, MatchCandidate candidate) {
        for (MatchScoreProvider provider : providers) {
            java.util.Optional<MatchScoreProvider.LlmMatchResult> result = provider.score(profile, candidate);
            if (result.isPresent()) return result;
        }
        return java.util.Optional.empty();
    }

    public List<MatchScoreProvider> providers() { return providers; }
}
