package com.tvtracker.match;

import tools.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class LlmResponseParsing {
    private static final Logger log = LoggerFactory.getLogger(LlmResponseParsing.class);

    private LlmResponseParsing() {}

    public static Integer parsePercent(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        double value;
        try {
            if (node.isNumber()) value = node.asDouble();
            else if (node.isString()) value = Double.parseDouble(node.asText().trim());
            else return null;
        } catch (NumberFormatException e) {
            return null;
        }
        if (!Double.isFinite(value)) return null;
        return (int) Math.round(Math.max(0, Math.min(100, value)));
    }

    public static String confidence(JsonNode node) {
        String confidence = node == null || node.isMissingNode() || node.isNull()
                ? "low" : node.asText("low").trim().toLowerCase(Locale.ROOT);
        return List.of("low", "medium", "high").contains(confidence) ? confidence : "low";
    }

    public static String firstBalancedObject(String content) {
        if (content == null) return null;
        String text = content.trim();
        if (text.startsWith("```")) {
            text = text.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int start = -1;
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (start < 0) {
                if (current == '{') {
                    start = index;
                    depth = 1;
                }
            } else if (inString) {
                if (escaped) escaped = false;
                else if (current == '\\') escaped = true;
                else if (current == '"') inString = false;
            } else if (current == '"') {
                inString = true;
            } else if (current == '{') {
                depth++;
            } else if (current == '}' && --depth == 0) {
                return text.substring(start, index + 1);
            }
        }
        return null;
    }

    public static String trimReason(String provider, String reason, int maxWords) {
        String trimmed = reason.trim().replaceAll("\\s+", " ");
        String[] words = trimmed.split(" ");
        if (words.length <= maxWords) return trimmed;
        String limited = String.join(" ", Arrays.copyOf(words, maxWords));
        int sentenceEnd = Math.max(limited.lastIndexOf('.'),
                Math.max(limited.lastIndexOf('!'), limited.lastIndexOf('?')));
        String result = sentenceEnd >= 0 ? limited.substring(0, sentenceEnd + 1).trim() : limited;
        log.debug("AI match provider={} reason exceeded {} words; truncated from {} to {} words",
                provider, maxWords, words.length, result.split("\\s+").length);
        return result;
    }
}
