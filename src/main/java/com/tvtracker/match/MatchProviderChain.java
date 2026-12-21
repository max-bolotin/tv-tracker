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
    private final List<DossierTextProvider> dossierProviders;
    private final List<DossierTextProvider> judgmentProviders;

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
                              @Value("${features.ai-match.openai.timeout:PT20S}") Duration openAiTimeout,
                              @Value("${features.ai-match.max-reason-words:45}") int maxReasonWords,
                              @Value("${features.ai-match.groq.max-completion-tokens:2500}") int groqMaxCompletionTokens,
                              @Value("${features.ai-match.groq.max-input-tokens:5000}") int groqMaxInputTokens,
                              @Value("${features.ai-match.groq.request-params:}") String groqRequestParams,
                              @Value("${features.ai-match.gemini.max-completion-tokens:2500}") int geminiMaxCompletionTokens,
                              @Value("${features.ai-match.gemini.max-input-tokens:5000}") int geminiMaxInputTokens,
                              @Value("${features.ai-match.gemini.request-params:}") String geminiRequestParams,
                              @Value("${features.ai-match.openai.max-completion-tokens:2500}") int openAiMaxCompletionTokens,
                              @Value("${features.ai-match.openai.max-input-tokens:5000}") int openAiMaxInputTokens,
                              @Value("${features.ai-match.openai.request-params:}") String openAiRequestParams,
                              @Value("${features.ai-match.openrouter.max-completion-tokens:2500}") int openRouterMaxCompletionTokens,
                              @Value("${features.ai-match.openrouter.max-input-tokens:5000}") int openRouterMaxInputTokens,
                              @Value("${features.ai-match.openrouter.request-params:}") String openRouterRequestParams,
                              @Value("${features.ai-match.dossier.providers:${features.ai-match.providers:groq,gemini,openai,openrouter}}") String dossierProviderOrder,
                              @Value("${features.ai-match.judgment.providers:${features.ai-match.providers:groq,gemini,openai,openrouter}}") String judgmentProviderOrder) {
        java.util.Map<String, OpenAiCompatibleClient> available = new java.util.LinkedHashMap<>();
        available.put("groq", new OpenAiCompatibleClient("groq", groqUrl, groqKey, groqModel,
                groqTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(groqTimeout).build(),
                debugLogging, groqMaxCompletionTokens, groqMaxInputTokens, maxReasonWords, groqRequestParams));
        available.put("gemini", new OpenAiCompatibleClient("gemini", geminiUrl, geminiKey, geminiModel,
                geminiTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(geminiTimeout).build(),
                debugLogging, geminiMaxCompletionTokens, geminiMaxInputTokens, maxReasonWords, geminiRequestParams));
        available.put("openai", new OpenAiCompatibleClient("openai", openAiUrl, openAiKey, openAiModel,
                openAiTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(openAiTimeout).build(),
                debugLogging, openAiMaxCompletionTokens, openAiMaxInputTokens, maxReasonWords, openAiRequestParams));
        available.put("openrouter", new OpenAiCompatibleClient("openrouter", openRouterUrl, openRouterKey, openRouterModel,
                openRouterTimeout, defaultCooldown, mapper, HttpClient.newBuilder().connectTimeout(openRouterTimeout).build(),
                debugLogging, openRouterMaxCompletionTokens, openRouterMaxInputTokens, maxReasonWords, openRouterRequestParams));
        this.providers = new ArrayList<>();
        for (String name : providerOrder.split(",")) {
            OpenAiCompatibleClient provider = available.get(name.trim().toLowerCase(java.util.Locale.ROOT));
            if (provider != null && provider.configured()) providers.add(provider);
        }
        this.dossierProviders = new ArrayList<>();
        for (String name : dossierProviderOrder.split(",")) {
            OpenAiCompatibleClient provider = available.get(name.trim().toLowerCase(java.util.Locale.ROOT));
            if (provider != null && provider.configured()) dossierProviders.add(provider);
        }
        this.judgmentProviders = new ArrayList<>();
        for (String name : judgmentProviderOrder.split(",")) {
            OpenAiCompatibleClient provider = available.get(name.trim().toLowerCase(java.util.Locale.ROOT));
            if (provider != null && provider.configured()) judgmentProviders.add(provider);
        }
        List<String> configuredNames = providers.stream().map(MatchScoreProvider::name).toList();
        log.debug("AI match providers configured: {}", configuredNames);
        log.debug("AI match text providers configured: dossier={} judgment={}",
                dossierProviders.stream().map(DossierTextProvider::name).toList(),
                judgmentProviders.stream().map(DossierTextProvider::name).toList());
        if (providers.isEmpty()) {
            log.debug("No AI match providers are configured; matches will use the heuristic scorer. "
                    + "Set a provider API key and model environment variable to enable AI requests.");
        }
    }

    public MatchProviderChain(List<MatchScoreProvider> providers) {
        this.providers = providers == null ? List.of() : List.copyOf(providers);
        this.dossierProviders = this.providers.stream()
                .filter(DossierTextProvider.class::isInstance)
                .map(DossierTextProvider.class::cast)
                .toList();
        this.judgmentProviders = this.dossierProviders;
    }

    public MatchProviderChain(List<MatchScoreProvider> providers, List<DossierTextProvider> dossierProviders) {
        this(providers, dossierProviders, dossierProviders);
    }

    public MatchProviderChain(List<MatchScoreProvider> providers, List<DossierTextProvider> dossierProviders,
                              List<DossierTextProvider> judgmentProviders) {
        this.providers = providers == null ? List.of() : List.copyOf(providers);
        this.dossierProviders = dossierProviders == null ? List.of() : List.copyOf(dossierProviders);
        this.judgmentProviders = judgmentProviders == null ? List.of() : List.copyOf(judgmentProviders);
    }

    public java.util.Optional<MatchScoreProvider.LlmMatchResult> score(TasteProfile profile, MatchCandidate candidate) {
        for (MatchScoreProvider provider : providers) {
            java.util.Optional<MatchScoreProvider.LlmMatchResult> result = provider.score(profile, candidate);
            if (result.isPresent()) return result;
        }
        return java.util.Optional.empty();
    }

    public List<MatchScoreProvider> providers() { return providers; }

    public List<DossierTextProvider> dossierProviders() { return dossierProviders; }

    public List<DossierTextProvider> judgmentProviders() { return judgmentProviders; }

    public int maxInputTokens() {
        return judgmentProviders.stream()
                .filter(OpenAiCompatibleClient.class::isInstance)
                .map(OpenAiCompatibleClient.class::cast)
                .mapToInt(OpenAiCompatibleClient::maxInputTokens)
                .min()
                .orElse(5000);
    }

    public long rateLimitResponseCount() {
        return java.util.stream.Stream.concat(dossierProviders.stream(), judgmentProviders.stream())
                .distinct()
                .mapToLong(DossierTextProvider::rateLimitResponseCount)
                .sum();
    }
}
