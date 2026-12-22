package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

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
    void salvagesRequiredFieldsFromFourMalformedRawReplies() throws Exception {
        List<String> malformedReplies = List.of(
                """
                {"positive_drivers":[{"driver":"dark humor","evidence":["South Park"]}},],
                 "percent":82.0,"confidence":"high",
                 "reason":"You enjoy dark humor and gritty action, like South Park and The Boys."}
                """,
                """
                {"low_rated_causes":[{"title":"Mr. Mercedes",cause":"slow pacing","confidence":"medium"}],
                 "percent":82.0,"confidence":"high",
                 "reason":"You enjoy sharp mysteries and character-focused stories."}
                """,
                """
                {"candidate_hits":{"positive":[{"trait":"serialized plot","driver":"serialized plot"}],
                 -neutral:["high production polish"]},
                 "percent":68,"confidence":"high",
                 "reason":"You appreciate serialized narratives, although slow pacing is a risk."}
                """
        );

        for (String malformed : malformedReplies) {
            MatchJudgmentParser.ParsedJudgment parsed = parser.parse(response(malformed));
            assertThat(parsed.percent()).isIn(58, 68, 82);
            assertThat(parsed.confidence()).isIn("high", "medium");
            assertThat(parsed.reason()).isNotBlank();
            assertThat(parsed.analysis().positiveDrivers()).isEmpty();
            assertThat(parsed.analysis().negativeDrivers()).isEmpty();
            assertThat(parsed.analysis().candidateHits().positive()).isEmpty();
        }
    }

    @Test
    void salvagesUnquotedReasonAndStripsDivTags() throws Exception {
        String malformed = """
                {"candidate_hits": -neutral,
                 "percent":68,"confidence":"high",
                 "reason":<div>You like character-led stories, though slow pacing is a risk.</div>}
                """;

        MatchJudgmentParser.ParsedJudgment parsed = parser.parse(response(malformed));

        assertThat(parsed.percent()).isEqualTo(68);
        assertThat(parsed.confidence()).isEqualTo("high");
        assertThat(parsed.reason()).isEqualTo("You like character-led stories, though slow pacing is a risk.");
    }

    @Test
    void validRawReplyKeepsItsNormalParsingResultAndAnalysis() throws Exception {
        String valid = """
                {
                  "positive_drivers":[{"driver":"slow-burn pacing","evidence":["Babylon Berlin","Breaking Bad"]}],
                  "negative_drivers":[{"driver":"weak procedural plotting","evidence":["The Recruit"]}],
                  "candidate_hits":{"positive":[{"trait":"crime/underworld","driver":"crime setting"}],
                    "negative":[],"neutral":["procedural/workplace"]},
                  "base_rate":81.6,
                  "counter_argument":"Slow middle-season pacing remains a risk.",
                  "percent":82,
                  "confidence":"high",
                  "reason":"You enjoy atmospheric crime sagas like Babylon Berlin and Breaking Bad, while slow middle seasons remain a risk."
                }
                """;

        assertThat(LlmResponseParsing.firstBalancedObject(valid)).isEqualTo(valid.trim());
        MatchJudgmentParser.ParsedJudgment parsed = parser.parse(response(valid));

        assertThat(parsed.percent()).isEqualTo(82);
        assertThat(parsed.confidence()).isEqualTo("high");
        assertThat(parsed.reason()).isEqualTo(
                "You enjoy atmospheric crime sagas like Babylon Berlin and Breaking Bad, while slow middle seasons remain a risk.");
        assertThat(parsed.analysis().positiveDrivers()).hasSize(1);
        assertThat(parsed.analysis().candidateHits().neutral()).containsExactly("procedural/workplace");
        assertThat(parsed.analysis().baseRate()).isEqualTo(82);
    }

    @Test
    void validMosquitoCoastReplyKeepsItsNormalParsingResult() throws Exception {
        String valid = """
                {
                  "positive_drivers":[{"driver":"serialized plot","evidence":["Babylon Berlin","Breaking Bad"]},
                    {"driver":"character-driven","evidence":["Better Call Saul","Breaking Bad"]}],
                  "negative_drivers":[{"driver":"frustrating character decisions","evidence":["Baby Reindeer","The Recruit"]}],
                  "low_rated_causes":[{"title":"Mr. Mercedes","cause":"slow middle-season pacing","confidence":"medium"}],
                  "candidate_hits":{"positive":[{"trait":"serialized plot","driver":"serialized plot"}],
                    "negative":[{"trait":"frustrating character decisions","driver":"frustrating character decisions"}],
                    "neutral":["Departure in tone and plotting from the original source novel"]},
                  "base_rate":73.0,
                  "counter_argument":"The candidate's focus on frustrating character decisions aligns with past dislikes.",
                  "percent":58.0,
                  "confidence":"medium",
                  "reason":"While you generally enjoy serialized dramas like Babylon Berlin and Breaking Bad, this fugitive thriller triggers your known aversion to frustrating character choices, similar to your low rating for The Recruit. Although the production values fit your tastes, the specific narrative flaws will likely cause you to bounce off."
                }
                """;

        assertThat(LlmResponseParsing.firstBalancedObject(valid)).isEqualTo(valid.trim());
        MatchJudgmentParser.ParsedJudgment parsed = parser.parse(response(valid));

        assertThat(parsed.percent()).isEqualTo(58);
        assertThat(parsed.confidence()).isEqualTo("medium");
        assertThat(parsed.analysis().positiveDrivers()).hasSize(2);
        assertThat(parsed.analysis().lowRatedCauses()).hasSize(1);
        assertThat(parsed.analysis().candidateHits().negative()).hasSize(1);
    }

    @Test
    void rejectsCodeFragmentReasonInsteadOfSalvagingIt() {
        ProviderTextResponse malformed = response("""
                {"candidate_hits": -neutral,
                 "percent":68,"confidence":"high",
                 "reason":isVideo() ? "..." : "You generally rate comedies very favorably."}
                """);

        assertThatThrownBy(() -> parser.parse(malformed))
                .isInstanceOf(MatchJudgmentParser.InvalidJudgmentException.class);
    }

    @Test
    void rejectsCodeFragmentReasonInsideValidJson() {
        ProviderTextResponse valid = response("""
                {"percent":68,"confidence":"high",
                 "reason":"isVideo() ? \\"...\\" : \\"You generally rate comedies very favorably.\\""}
                """);

        assertThatThrownBy(() -> parser.parse(valid))
                .isInstanceOf(MatchJudgmentParser.InvalidJudgmentException.class)
                .hasMessage("INVALID_REASON");
    }

    @Test
    void malformedReplyWithInvalidRequiredFieldIsStillRejected() {
        ProviderTextResponse invalid = response("""
                {"candidate_hits": -neutral,
                 "percent":101,"confidence":"high",
                 "reason":"There is enough text, but the percentage is out of range."}
                """);

        assertThatThrownBy(() -> parser.parse(invalid))
                .isInstanceOf(MatchJudgmentParser.InvalidJudgmentException.class)
                .hasMessage("JSON_PARSE");
    }

    @Test
    void substitutesConfiguredLikedThresholdInExactStageBPrompt() {
        String prompt = MatchJudgmentPrompt.systemPrompt(7.5);

        assertThat(prompt).contains("rate it 7.5 or higher", "share of titles rated 7.5+");
        assertThat(prompt).doesNotContain("{liked_threshold}");
        assertThat(prompt).contains("very simple, plain everyday language", "no metaphors");
    }

    private static ProviderTextResponse response(String content) {
        return new ProviderTextResponse("test", content, 200, "stop", "total_tokens=10");
    }
}
