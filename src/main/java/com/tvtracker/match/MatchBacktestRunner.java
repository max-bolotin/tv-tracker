package com.tvtracker.match;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
@Profile("ai-match-backtest")
public class MatchBacktestRunner implements ApplicationRunner, ApplicationContextAware {
    private static final Logger log = LoggerFactory.getLogger(MatchBacktestRunner.class);

    private final MatchBacktestService backtestService;
    private final String userId;
    private final int limit;
    private final int maxRateLimitResponses;
    private final String promptVersion;
    private ConfigurableApplicationContext applicationContext;

    public MatchBacktestRunner(MatchBacktestService backtestService,
                               @Value("${features.ai-match.backtest.user-id:${AI_MATCH_BACKTEST_USER_ID:}}")
                               String userId,
                               @Value("${features.ai-match.backtest.limit:${AI_MATCH_BACKTEST_LIMIT:30}}")
                               int limit,
                               @Value("${features.ai-match.backtest.max-rate-limit-responses:2}")
                               int maxRateLimitResponses,
                               @Value("${features.ai-match.judgment.prompt-version:stage-b-v1}")
                               String promptVersion) {
        this.backtestService = backtestService;
        this.userId = userId;
        this.limit = limit;
        this.maxRateLimitResponses = maxRateLimitResponses;
        this.promptVersion = promptVersion;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        try {
            MatchBacktestService.BacktestResult result =
                    backtestService.run(userId, limit, maxRateLimitResponses);
            for (MatchBacktestService.Prediction prediction : result.predictions()) {
                log.info("AI Match backtest title=\"{}\" type={} percent={} actual={} rating={} source={}",
                        prediction.title(), prediction.mediaType(), prediction.percent(),
                        prediction.actualLiked() ? 1 : 0, prediction.actualRating(), prediction.source());
            }
            String accuracy = result.accuracy() == null ? "n/a"
                    : String.format(Locale.ROOT, "%.1f%%", result.accuracy() * 100);
            String brier = result.brierScore() == null ? "n/a"
                    : String.format(Locale.ROOT, "%.4f", result.brierScore());
            log.info("AI Match backtest promptVersion={} predictions={} available={} limit={} "
                            + "accuracy={} brierScore={} rateLimitResponses={} aborted={}",
                    promptVersion,
                    result.predictions().size(), result.candidatesAvailable(), result.requestedLimit(),
                    accuracy, brier, result.rateLimitResponses(), result.abortedForRateLimits());
            if (result.abortedForRateLimits()) {
                log.warn("AI Match backtest stopped after repeated HTTP 429 responses.");
            }
        } finally {
            if (applicationContext != null) applicationContext.close();
        }
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = (ConfigurableApplicationContext) applicationContext;
    }
}
