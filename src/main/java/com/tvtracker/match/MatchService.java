package com.tvtracker.match;

import com.tvtracker.model.Actor;
import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.provider.MetadataService;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MatchService {
    private static final Logger log = LoggerFactory.getLogger(MatchService.class);
    private final JsonStorageService showStorage;
    private final MovieStorageService movieStorage;
    private final MetadataService metadata;
    private final TasteProfileService tasteProfileService;
    private final HeuristicMatchScorer heuristicScorer;
    private final MatchProviderChain providerChain;
    private final MatchScoreStorage cache;
    private final DossierService dossierService;
    private final TasteProfileContextBuilder contextBuilder;
    private final MatchJudgmentParser judgmentParser;
    private final UserAiProviderSettingsService userProviderSettings;
    private final Clock clock;
    private final Duration cacheTtl;
    private final Duration cooldown;
    private final int llmDailyLimit;
    private final int backfillDailyLimit;
    private final double heuristicWeight;
    private final double llmWeight;
    private final double likedThreshold;
    private final int judgmentMaxOutputTokens;
    private final int maxReasonWords;
    private final String promptVersion;
    private final boolean debugLogging;
    private final Map<String, Integer> dailyCalls = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastPost = new ConcurrentHashMap<>();
    private volatile LocalDate callDate;

    @Autowired
    public MatchService(JsonStorageService showStorage,
                        MovieStorageService movieStorage,
                        MetadataService metadata,
                        TasteProfileService tasteProfileService,
                        HeuristicMatchScorer heuristicScorer,
                        MatchProviderChain providerChain,
                        MatchScoreStorage cache,
                        DossierService dossierService,
                        TasteProfileContextBuilder contextBuilder,
                        MatchJudgmentParser judgmentParser,
                        UserAiProviderSettingsService userProviderSettings,
                        Clock clock,
                        @Value("${features.ai-match.cache-ttl:P30D}") Duration cacheTtl,
                        @Value("${features.ai-match.cooldown:PT5S}") Duration cooldown,
                        @Value("${features.ai-match.llm-daily-limit:1000}") int llmDailyLimit,
                        @Value("${features.ai-match.backfill.daily-limit:10}") int backfillDailyLimit,
                        @Value("${features.ai-match.heuristic-weight:0.6}") double heuristicWeight,
                        @Value("${features.ai-match.llm-weight:0.4}") double llmWeight,
                        @Value("${features.ai-match.liked-threshold:7.0}") double likedThreshold,
                        @Value("${features.ai-match.judgment.max-output-tokens:2500}") int judgmentMaxOutputTokens,
                        @Value("${features.ai-match.max-reason-words:45}") int maxReasonWords,
                        @Value("${features.ai-match.judgment.prompt-version:stage-b-v1}") String promptVersion,
                        @Value("${features.ai-match.debug-logging:false}") boolean debugLogging) {
        this.showStorage = showStorage;
        this.movieStorage = movieStorage;
        this.metadata = metadata;
        this.tasteProfileService = tasteProfileService;
        this.heuristicScorer = heuristicScorer;
        this.providerChain = providerChain;
        this.cache = cache;
        this.dossierService = dossierService;
        this.contextBuilder = contextBuilder;
        this.judgmentParser = judgmentParser;
        this.userProviderSettings = userProviderSettings;
        this.clock = clock;
        this.cacheTtl = cacheTtl;
        this.cooldown = cooldown;
        this.llmDailyLimit = llmDailyLimit;
        this.backfillDailyLimit = Math.max(0, backfillDailyLimit);
        this.heuristicWeight = heuristicWeight;
        this.llmWeight = llmWeight;
        this.likedThreshold = likedThreshold;
        this.judgmentMaxOutputTokens = judgmentMaxOutputTokens;
        this.maxReasonWords = maxReasonWords;
        this.promptVersion = promptVersion;
        this.debugLogging = debugLogging;
        this.callDate = LocalDate.now(clock);
    }

    public Optional<MatchScoreResult> getCached(String userId, long tmdbId, String mediaType) throws IOException {
        TasteProfile profile = loadProfile(userId);
        String profileHash = tasteProfileService.profileHash(profile)
                + ":" + userProviderSettings.cacheFingerprint(userId);
        String normalizedMediaType = "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
        String key = key(userId, normalizedMediaType, tmdbId, profileHash, promptVersion);
        return cache.find(key, cacheTtl).map(entry -> withCached(entry.result(), true));
    }

    public MatchScoreResult compute(String userId, long tmdbId, String mediaType, boolean refresh)
            throws IOException {
        if (tmdbId <= 0) throw new IllegalArgumentException("A positive tmdbId is required");
        String normalizedMediaType = "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
        TasteProfile profile = loadProfile(userId);
        String profileHash = tasteProfileService.profileHash(profile)
                + ":" + userProviderSettings.cacheFingerprint(userId);
        String key = key(userId, normalizedMediaType, tmdbId, profileHash, promptVersion);
        if (!refresh) {
            Optional<MatchCacheEntry> cached = cache.find(key, cacheTtl);
            if (cached.isPresent()) return withCached(cached.get().result(), true);
        }

        Instant now = clock.instant();
        String postKey = userId + ":" + normalizedMediaType + ":" + tmdbId;
        Instant last = lastPost.get(postKey);
        if (!refresh && last != null && last.plus(cooldown).isAfter(now)) {
            Optional<MatchCacheEntry> existing = cache.find(key, cacheTtl);
            if (existing.isPresent()) return withCached(existing.get().result(), true);
        }
        lastPost.put(postKey, now);

        MatchCandidate candidate = loadCandidate(normalizedMediaType, tmdbId);
        HeuristicScoreResult heuristic = heuristicScorer.score(profile, candidate);
        if (heuristic.insufficientData()) {
            MatchScoreResult insufficient = new MatchScoreResult(50, "UNSURE", "low",
                    heuristic.reason(), "HEURISTIC", null, false, now,
                    heuristic.ratingCount(), heuristic.minRatings());
            cache.put(new MatchCacheEntry(key, userId, normalizedMediaType + ":" + tmdbId,
                    profileHash, insufficient, now.plus(cacheTtl)));
            return insufficient;
        }

        MatchScoreResult result;
        MatchAnalysis analysis = null;
        if (!llmCallAllowed(userId, now)) {
            log.debug("AI match daily request limit reached; using heuristic result");
            result = heuristicResult(heuristic, null, false, now,
                    "The app's daily AI limit has been reached. Try again tomorrow.");
        } else {
            JudgmentOutcome outcome = judge(userId, profile, candidate);
            if (outcome.judgment() != null) {
                ProviderJudgment judgment = outcome.judgment();
                MatchJudgmentParser.ParsedJudgment response = judgment.parsed();
                int percent = clamp((int) Math.round(
                        heuristic.percent() * heuristicWeight + response.percent() * llmWeight));
                String reason = trimReason(response.reason());
                result = new MatchScoreResult(percent, MatchScoreResult.verdictFor(percent),
                        response.confidence(), reason, "LLM", judgment.provider(), false, now);
                analysis = response.analysis();
                if (debugLogging) {
                    log.debug("AI match analysis provider={} analysis={}", judgment.provider(), analysis);
                }
            } else {
                log.debug("AI match providers exhausted; using heuristic result");
                result = heuristicResult(heuristic, null, false, now, outcome.warning());
            }
        }
        if ("LLM".equals(result.source())) {
            cache.put(new MatchCacheEntry(key, userId, normalizedMediaType + ":" + tmdbId,
                    profileHash, result, now.plus(cacheTtl), analysis));
        }
        return result;
    }

    public MatchScoreResult predictForBacktest(String userId, TasteProfile profile, MatchCandidate candidate)
            throws IOException {
        Instant now = clock.instant();
        HeuristicScoreResult heuristic = heuristicScorer.score(profile, candidate);
        if (heuristic.insufficientData()) {
            return new MatchScoreResult(50, "UNSURE", "low", heuristic.reason(), "HEURISTIC", null,
                    false, now, heuristic.ratingCount(), heuristic.minRatings());
        }
        if (!llmCallAllowed(userId, now)) return heuristicResult(heuristic, null, false, now);

        JudgmentOutcome outcome = judge(userId, profile, candidate);
        if (outcome.judgment() == null) return heuristicResult(heuristic, null, false, now, outcome.warning());

        ProviderJudgment judgment = outcome.judgment();
        MatchJudgmentParser.ParsedJudgment response = judgment.parsed();
        int percent = clamp((int) Math.round(
                heuristic.percent() * heuristicWeight + response.percent() * llmWeight));
        return new MatchScoreResult(percent, MatchScoreResult.verdictFor(percent), response.confidence(),
                trimReason(response.reason()), "LLM", judgment.provider(), false, now);
    }

    public long rateLimitResponseCount() {
        return providerChain.rateLimitResponseCount();
    }

    private JudgmentOutcome judge(String userId, TasteProfile profile, MatchCandidate candidate) throws IOException {
        List<DossierTextProvider> providers = providerChain.judgmentProviders();
        String systemPrompt = MatchJudgmentPrompt.systemPrompt(likedThreshold);
        TitleDossier candidateDossier = dossierService.getOrGenerate(candidate).orElse(null);
        TasteProfileContextBuilder.ProfileContext context =
                contextBuilder.build(profile, candidate, candidateDossier, systemPrompt);
        for (DossierTextProvider provider : providers) {
            Optional<ProviderTextResponse> generated = provider.generateText(
                    systemPrompt, context.userMessage(), provider.completionTokenBudget(judgmentMaxOutputTokens));
            if (generated.isEmpty()) continue;
            ProviderTextResponse response = generated.get();
            try {
                return new JudgmentOutcome(new ProviderJudgment(provider.name(), judgmentParser.parse(response)), null);
            } catch (MatchJudgmentParser.InvalidJudgmentException e) {
                response.logRejected(e.rejection());
            }
        }
        Optional<OpenAiCompatibleClient> userProvider = userProviderSettings.providerFor(userId);
        if (userProvider.isEmpty()) return new JudgmentOutcome(null, null);
        OpenAiCompatibleClient provider = userProvider.get();
        Optional<ProviderTextResponse> generated = provider.generateText(
                systemPrompt, context.userMessage(), provider.completionTokenBudget(judgmentMaxOutputTokens));
        if (generated.isEmpty()) {
            return new JudgmentOutcome(null, userProviderSettings.runtimeFailureMessage(provider));
        }
        try {
            return new JudgmentOutcome(new ProviderJudgment(provider.name(),
                    judgmentParser.parse(generated.get())), null);
        } catch (MatchJudgmentParser.InvalidJudgmentException e) {
            generated.get().logRejected(e.rejection());
            return new JudgmentOutcome(null,
                    "Your saved AI provider returned an invalid response. Test or edit it in provider settings.");
        }
    }

    public void checkCooldown(String userId, long tmdbId, String mediaType) throws IOException {
        // Cooldown is applied in compute; retained as a separate hook for controller tests.
    }

    private synchronized boolean llmCallAllowed(String userId, Instant now) {
        refreshDailyCallDate();
        int calls = dailyCalls.getOrDefault(userId, 0);
        if (calls >= llmDailyLimit) return false;
        dailyCalls.put(userId, calls + 1);
        return true;
    }

    public boolean reserveLlmCall(String userId, Instant now) {
        synchronized (this) {
            refreshDailyCallDate();
            if (backfillDailyLimit == 0
                    || llmDailyLimit <= 1
                    || backfillCalls.getOrDefault(userId, 0) >= backfillDailyLimit
                    || dailyCalls.getOrDefault(userId, 0) >= llmDailyLimit - 1) return false;
            if (!llmCallAllowed(userId, now)) return false;
            backfillCalls.merge(userId, 1, Integer::sum);
            return true;
        }
    }

    private final Map<String, Integer> backfillCalls = new ConcurrentHashMap<>();

    private void refreshDailyCallDate() {
        LocalDate date = LocalDate.now(clock);
        if (!date.equals(callDate)) {
            callDate = date;
            dailyCalls.clear();
            backfillCalls.clear();
        }
    }

    private TasteProfile loadProfile(String userId) throws IOException {
        return tasteProfileService.build(showStorage.loadAll(userId), movieStorage.load(userId));
    }

    private MatchCandidate loadCandidate(String mediaType, long tmdbId) {
        try {
            if ("movie".equals(mediaType)) {
                MovieEntry movie = metadata.fetchMovieDetails(tmdbId, false).movie();
                return new MatchCandidate(tmdbId, "movie", movie.title,
                        year(movie.releaseDate), movie.matchGenres, List.of(), List.of(),
                        actorNames(movie.cast), List.of(), movie.overview,
                        parseImdb(movie.imdbRating));
            }
            TrackedShow show = metadata.fetchDetails(tmdbId, null, false);
            return new MatchCandidate(tmdbId, "tv", show.title,
                    show.firstAirYear, show.matchGenres, List.of(), show.matchCreators,
                    actorNames(show.cast), show.matchNetworks, show.overview,
                    parseImdb(show.imdbRating));
        } catch (Exception e) {
            return new MatchCandidate(tmdbId, mediaType, "Unknown title",
                    null, List.of(), List.of(), List.of(), List.of(), List.of(), null, null);
        }
    }

    private MatchScoreResult heuristicResult(HeuristicScoreResult heuristic, String provider,
                                             boolean cached, Instant now) {
        return heuristicResult(heuristic, provider, cached, now, null);
    }

    private MatchScoreResult heuristicResult(HeuristicScoreResult heuristic, String provider,
                                             boolean cached, Instant now, String providerWarning) {
        int percent = heuristic.percent();
        return new MatchScoreResult(percent, MatchScoreResult.verdictFor(percent),
                heuristic.confidence(), heuristic.reason(), "HEURISTIC", provider, cached, now,
                null, null, providerWarning);
    }

    private MatchScoreResult withCached(MatchScoreResult result, boolean cached) {
        return new MatchScoreResult(result.percent(), result.verdict(), result.confidence(),
                result.reason(), result.source(), result.provider(), cached, result.computedAt(),
                result.ratingCount(), result.requiredRatings(), result.providerWarning());
    }

    private static String key(String userId, String mediaType, long tmdbId, String profileHash,
                              String promptVersion) {
        return userId + "|" + mediaType + "|" + tmdbId + "|" + profileHash + "|" + promptVersion;
    }

    private static int clamp(int value) {
        return Math.max(5, Math.min(97, value));
    }

    private static Integer year(String date) {
        if (date == null || date.length() < 4) return null;
        try { return Integer.parseInt(date.substring(0, 4)); } catch (Exception e) { return null; }
    }

    private static Double parseImdb(String value) {
        if (value == null) return null;
        try { return Double.parseDouble(value); } catch (Exception e) { return null; }
    }

    private static List<String> actorNames(List<Actor> cast) {
        if (cast == null) return List.of();
        return cast.stream().filter(actor -> actor != null && actor.name != null)
                .map(actor -> actor.name).limit(5).toList();
    }

    private String trimReason(String reason) {
        if (reason == null) return "This match reflects your rating pattern.";
        String[] words = reason.trim().split("\\s+");
        if (words.length <= maxReasonWords) return reason.trim();
        return String.join(" ", java.util.Arrays.copyOf(words, maxReasonWords)).trim();
    }

    private record ProviderJudgment(String provider, MatchJudgmentParser.ParsedJudgment parsed) {}

    private record JudgmentOutcome(ProviderJudgment judgment, String warning) {}
}
