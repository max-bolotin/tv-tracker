package com.tvtracker.match;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

@Component
public class MatchJudgmentParser {
    private static final Pattern CODE_ARTIFACT = Pattern.compile("[\\w$.]+\\(\\)\\s*\\?");
    private final ObjectMapper mapper;
    private final int maxReasonWords;

    public MatchJudgmentParser(ObjectMapper mapper,
                               @Value("${features.ai-match.max-reason-words:60}") int maxReasonWords) {
        this.mapper = mapper;
        this.maxReasonWords = maxReasonWords;
    }

    public ParsedJudgment parse(ProviderTextResponse response) throws InvalidJudgmentException {
        String json = LlmResponseParsing.firstBalancedObject(response.content());
        if (json == null) throw new InvalidJudgmentException("JSON_PARSE");
        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (Exception e) {
            throw new InvalidJudgmentException("JSON_PARSE");
        }
        if (root == null || !root.isObject()) throw new InvalidJudgmentException("JSON_PARSE");

        JsonNode percentNode = root.path("percent");
        Integer percent = LlmResponseParsing.parsePercent(percentNode);
        if (percent == null) {
            throw new InvalidJudgmentException(
                    percentNode.isMissingNode() || percentNode.isNull() ? "MISSING_FIELD" : "PERCENT_OUT_OF_RANGE");
        }
        JsonNode reasonNode = root.path("reason");
        String reason = reasonNode.isString() ? reasonNode.asText().trim() : "";
        if (reason.isEmpty()) throw new InvalidJudgmentException("MISSING_FIELD");
        reason = LlmResponseParsing.trimReason(response.provider(), reason, maxReasonWords);
        if (CODE_ARTIFACT.matcher(reason).find()) {
            throw new InvalidJudgmentException("INVALID_REASON");
        }
        String confidence = LlmResponseParsing.confidence(root.path("confidence"));
        return new ParsedJudgment(percent, confidence, reason, parseAnalysis(root));
    }

    private MatchAnalysis parseAnalysis(JsonNode root) {
        return new MatchAnalysis(driverEvidence(root.path("positive_drivers"), 4),
                driverEvidence(root.path("negative_drivers"), 4),
                lowRatedCauses(root.path("low_rated_causes")),
                candidateHits(root.path("candidate_hits")),
                LlmResponseParsing.parsePercent(root.path("base_rate")),
                text(root.path("counter_argument")));
    }

    private List<MatchAnalysis.DriverEvidence> driverEvidence(JsonNode node, int limit) {
        if (!node.isArray()) return List.of();
        List<MatchAnalysis.DriverEvidence> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isObject()) continue;
            String driver = text(item.path("driver"));
            if (driver.isBlank()) continue;
            List<String> evidence = strings(item.path("evidence"), 2);
            result.add(new MatchAnalysis.DriverEvidence(driver, evidence));
            if (result.size() == limit) break;
        }
        return result;
    }

    private List<MatchAnalysis.LowRatedCause> lowRatedCauses(JsonNode node) {
        if (!node.isArray()) return List.of();
        List<MatchAnalysis.LowRatedCause> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isObject()) continue;
            String title = text(item.path("title"));
            String cause = text(item.path("cause"));
            if (title.isBlank() && cause.isBlank()) continue;
            String confidence = LlmResponseParsing.confidence(item.path("confidence"));
            result.add(new MatchAnalysis.LowRatedCause(title, cause, confidence));
            if (result.size() == 5) break;
        }
        return result;
    }

    private MatchAnalysis.CandidateHits candidateHits(JsonNode node) {
        if (!node.isObject()) return MatchAnalysis.CandidateHits.empty();
        return new MatchAnalysis.CandidateHits(traitHits(node.path("positive")),
                traitHits(node.path("negative")), strings(node.path("neutral"), 4));
    }

    private List<MatchAnalysis.TraitHit> traitHits(JsonNode node) {
        if (!node.isArray()) return List.of();
        List<MatchAnalysis.TraitHit> result = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isObject()) continue;
            String trait = text(item.path("trait"));
            String driver = text(item.path("driver"));
            if (trait.isBlank() && driver.isBlank()) continue;
            result.add(new MatchAnalysis.TraitHit(trait, driver));
            if (result.size() == 4) break;
        }
        return result;
    }

    private List<String> strings(JsonNode node, int limit) {
        if (!node.isArray()) return List.of();
        List<String> result = new ArrayList<>();
        for (JsonNode item : node) {
            String value = text(item);
            if (!value.isBlank()) result.add(value);
            if (result.size() == limit) break;
        }
        return result;
    }

    private static String text(JsonNode node) {
        return node != null && node.isString() ? node.asText().trim() : "";
    }

    public record ParsedJudgment(int percent, String confidence, String reason, MatchAnalysis analysis) {}

    public static final class InvalidJudgmentException extends Exception {
        private final String rejection;

        private InvalidJudgmentException(String rejection) {
            super(rejection);
            this.rejection = rejection;
        }

        public String rejection() {
            return rejection;
        }
    }
}
