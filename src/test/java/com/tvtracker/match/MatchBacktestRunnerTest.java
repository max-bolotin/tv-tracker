package com.tvtracker.match;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.DefaultApplicationArguments;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MatchBacktestRunnerTest {
    @Test
    void logsTheNumberOfPredictionsIncludedInBlendMetrics() throws Exception {
        MatchBacktestService service = mock(MatchBacktestService.class);
        when(service.run("user", 10, 2)).thenReturn(new MatchBacktestService.BacktestResult(
                10, 2, List.of(
                prediction("With LLM", 70),
                new MatchBacktestService.Prediction("Without LLM", "tv", 2024, 5,
                        false, 40, 40, null, 0.5, "HEURISTIC")),
                false, 0, 0.5, 0.2, 0.25, List.of()));
        MatchBacktestRunner runner = new MatchBacktestRunner(service, "user", 10, 2, "test-v1");

        Logger logger = (Logger) LoggerFactory.getLogger(MatchBacktestRunner.class);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.setLevel(Level.INFO);
        logger.addAppender(appender);
        try {
            runner.run(new DefaultApplicationArguments());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(originalLevel);
        }

        assertThat(appender.list).anySatisfy(event ->
                assertThat(event.getFormattedMessage()).contains("blendN=1"));
    }

    @Test
    void logsSummaryAndBlendsWhenRunAborts() throws Exception {
        MatchBacktestService service = mock(MatchBacktestService.class);
        when(service.run("user", 10, 2)).thenReturn(new MatchBacktestService.BacktestResult(
                10, 2, List.of(prediction("Completed", 70)),
                true, 2, 1.0, 0.09, 0.25,
                List.of(new MatchBacktestService.BlendResult(0.15, 1.0, 0.04))));
        MatchBacktestRunner runner = new MatchBacktestRunner(service, "user", 10, 2, "test-v1");

        Logger logger = (Logger) LoggerFactory.getLogger(MatchBacktestRunner.class);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.setLevel(Level.INFO);
        logger.addAppender(appender);
        try {
            runner.run(new DefaultApplicationArguments());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(originalLevel);
        }

        assertThat(appender.list).anySatisfy(event ->
                assertThat(event.getFormattedMessage()).contains("aborted=true", "blendN=1"));
        assertThat(appender.list).anySatisfy(event ->
                assertThat(event.getFormattedMessage()).contains("AI Match backtest blend", "heuristicWeight=0.15"));
    }

    private static MatchBacktestService.Prediction prediction(String title, int llmPercent) {
        return new MatchBacktestService.Prediction(title, "tv", 2024, 8,
                true, llmPercent, 60, llmPercent, 0.5, "LLM");
    }
}
