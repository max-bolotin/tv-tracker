package com.tvtracker.match;

import com.tvtracker.model.MovieEntry;
import com.tvtracker.model.TrackedShow;
import com.tvtracker.storage.JsonStorageService;
import com.tvtracker.storage.MovieStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Component
public class DossierBackfillScheduler {
    private static final Logger log = LoggerFactory.getLogger(DossierBackfillScheduler.class);

    private final JsonStorageService showStorage;
    private final MovieStorageService movieStorage;
    private final TasteProfileService tasteProfileService;
    private final TasteProfileContextBuilder contextBuilder;
    private final DossierService dossierService;
    private final MatchService matchService;
    private final Clock clock;
    private final boolean enabled;
    private final int requestsPerRun;

    @Autowired
    public DossierBackfillScheduler(JsonStorageService showStorage, MovieStorageService movieStorage,
                                    TasteProfileService tasteProfileService,
                                    TasteProfileContextBuilder contextBuilder,
                                    DossierService dossierService, MatchService matchService, Clock clock,
                                    @Value("${features.ai-match.backfill.enabled:${AI_MATCH_BACKFILL_ENABLED:false}}")
                                    boolean enabled,
                                    @Value("${features.ai-match.backfill.requests-per-run:1}") int requestsPerRun) {
        this.showStorage = showStorage;
        this.movieStorage = movieStorage;
        this.tasteProfileService = tasteProfileService;
        this.contextBuilder = contextBuilder;
        this.dossierService = dossierService;
        this.matchService = matchService;
        this.clock = clock;
        this.enabled = enabled;
        this.requestsPerRun = Math.max(0, requestsPerRun);
    }

    @Scheduled(fixedDelayString = "${features.ai-match.backfill.interval-ms:30000}")
    public void scheduledBackfill() {
        try {
            runBackfillBatch();
        } catch (IOException e) {
            throw new IllegalStateException("AI title dossier backfill failed", e);
        }
    }

    public synchronized int runBackfillBatch() throws IOException {
        if (!enabled || requestsPerRun == 0 || !dossierService.hasAvailableProvider()) return 0;
        Map<String, TitleDossier> cached = dossierService.findAllCached();
        Map<String, BackfillTarget> targets = collectTargets(cached);
        int attempted = 0;
        int generated = 0;
        Set<String> exhaustedOwners = new TreeSet<>();
        for (BackfillTarget target : targets.values().stream()
                .sorted(Comparator.comparingInt(BackfillTarget::priority).reversed()
                        .thenComparing(BackfillTarget::key))
                .toList()) {
            if (attempted >= requestsPerRun || !dossierService.hasAvailableProvider()) break;
            if (cached.containsKey(target.key)) continue;

            boolean dailyLimitReserved = false;
            for (String userId : target.owners) {
                if (exhaustedOwners.contains(userId)) continue;
                if (matchService.reserveLlmCall(userId, clock.instant())) {
                    dailyLimitReserved = true;
                    break;
                }
                exhaustedOwners.add(userId);
            }
            if (!dailyLimitReserved) continue;

            attempted++;
            if (dossierService.getOrGenerate(target.candidate).isPresent()) generated++;
        }
        if (attempted > 0) {
            log.debug("AI title dossier backfill processed {} title(s); generated {}", attempted, generated);
        }
        return generated;
    }

    private Map<String, BackfillTarget> collectTargets(Map<String, TitleDossier> cached) throws IOException {
        Set<String> userIds = new TreeSet<>(showStorage.listUserIds());
        userIds.addAll(movieStorage.listUserIds());
        Map<String, BackfillTarget> targets = new LinkedHashMap<>();
        for (String userId : userIds) {
            List<TrackedShow> shows = showStorage.loadForImport(userId);
            List<MovieEntry> movies = movieStorage.load(userId);
            TasteProfile profile = tasteProfileService.build(shows, movies);
            Map<String, Integer> priorities = contextBuilder.backfillPriorities(profile, cached);
            for (TasteProfile.RatedTitle ratedTitle : profile.ratedTitles()) {
                if (ratedTitle.tmdbId() == null || ratedTitle.tmdbId() <= 0) continue;
                String key = key(ratedTitle.mediaType(), ratedTitle.tmdbId());
                BackfillTarget target = targets.computeIfAbsent(key,
                        ignored -> new BackfillTarget(key, candidate(ratedTitle)));
                target.owners.add(userId);
                target.priority += priorities.getOrDefault(key, 0);
            }
        }
        return targets;
    }

    private static MatchCandidate candidate(TasteProfile.RatedTitle ratedTitle) {
        Double imdb = null;
        if (ratedTitle.imdbRating() != null) {
            try { imdb = Double.parseDouble(ratedTitle.imdbRating()); } catch (NumberFormatException ignored) {}
        }
        return new MatchCandidate(ratedTitle.tmdbId(), keyMediaType(ratedTitle.mediaType()),
                ratedTitle.title(), ratedTitle.year(), ratedTitle.genres(), ratedTitle.keywords(),
                List.of(), List.of(), List.of(), ratedTitle.overview(), imdb);
    }

    private static String key(String mediaType, long tmdbId) {
        return keyMediaType(mediaType) + ":" + tmdbId;
    }

    private static String keyMediaType(String mediaType) {
        return "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
    }

    private static final class BackfillTarget {
        private final String key;
        private final MatchCandidate candidate;
        private final Set<String> owners = new LinkedHashSet<>();
        private int priority;

        private BackfillTarget(String key, MatchCandidate candidate) {
            this.key = key;
            this.candidate = candidate;
        }

        private String key() { return key; }

        private int priority() { return priority; }
    }
}
