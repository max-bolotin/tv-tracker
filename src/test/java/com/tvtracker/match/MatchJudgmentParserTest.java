package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MatchJudgmentParserTest {
    private final MatchJudgmentParser parser = new MatchJudgmentParser(new ObjectMapper(), 45);

    @Test
    void parsesFencedAnalysisAndLenientScoreFields() throws Exception {
        String responseText = """
                ```json
                {
                  "positive_drivers":[{"driver":"character focus","evidence":["Example One","Example Two"]}],
                  "negative_drivers":[{"driver":"slow pacing","evidence":["Example Three"]}],
                  "low_rated_causes":[{"title":"Example Three","cause":"long setup","confidence":"MEDIUM"}],
                  "candidate_hits":{"positive":[{"trait":"ensemble","driver":"character focus"}],
                    "negative":[],"neutral":["uncertain adaptation"]},
                  "base_rate":"61.2",
                  "counter_argument":"The premise may be too detached.",
                  "percent":"104.6",
                  "confidence":"MeDiUm",
                  "reason":"You respond to character-focused stories, as shown by Example One and Example Two. Example Three rated lower after its long setup, which is not clearly central here, so the estimate remains positive but not certain."
                }
                ```
                """;
        ProviderTextResponse response = new ProviderTextResponse("groq", responseText, 200, "stop",
                "prompt_tokens=100,completion_tokens=50,reasoning_tokens=10,total_tokens=150");

        MatchJudgmentParser.ParsedJudgment parsed = parser.parse(response);

        assertThat(parsed.percent()).isEqualTo(100);
        assertThat(parsed.confidence()).isEqualTo("medium");
        assertThat(parsed.reason()).contains("Example One", "Example Three");
        assertThat(parsed.analysis().positiveDrivers()).hasSize(1);
        assertThat(parsed.analysis().baseRate()).isEqualTo(61);
        assertThat(parsed.analysis().candidateHits().positive()).hasSize(1);
    }

    @Test
    void rejectsUnparseablePercentAndEmptyReasonWithSpecificDiagnostics() {
        ProviderTextResponse badPercent = response("{\"percent\":\"high\",\"reason\":\"A reason.\"}");
        ProviderTextResponse emptyReason = response("{\"percent\":50,\"reason\":\"  \"}");

        assertThatThrownBy(() -> parser.parse(badPercent))
                .isInstanceOf(MatchJudgmentParser.InvalidJudgmentException.class)
                .hasMessage("PERCENT_OUT_OF_RANGE");
        assertThatThrownBy(() -> parser.parse(emptyReason))
                .isInstanceOf(MatchJudgmentParser.InvalidJudgmentException.class)
                .hasMessage("MISSING_FIELD");
    }

    @Test
    void substitutesConfiguredLikedThresholdInExactStageBPrompt() {
        String prompt = MatchJudgmentPrompt.systemPrompt(7.5);

        assertThat(prompt).contains("rate it 7.5 or higher", "share of titles rated 7.5+");
        assertThat(prompt).doesNotContain("{liked_threshold}");
    }

    private static ProviderTextResponse response(String content) {
        return new ProviderTextResponse("test", content, 200, "stop", "total_tokens=10");
    }
}
