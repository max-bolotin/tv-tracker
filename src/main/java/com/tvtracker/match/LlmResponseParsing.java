package com.tvtracker.match;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class LlmResponseParsing {
    private static final Logger log = LoggerFactory.getLogger(LlmResponseParsing.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern NUMBER = Pattern.compile("-?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");
    private static final Pattern DIV_TAG = Pattern.compile("</?div\\b[^>]*>", Pattern.CASE_INSENSITIVE);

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
                String json = text.substring(start, index + 1);
                try {
                    MAPPER.readTree(json);
                    return json;
                } catch (Exception ignored) {
                    return salvageOrOriginal(text, json);
                }
            }
        }
        return salvageOrOriginal(text, null);
    }

    private static String salvageOrOriginal(String raw, String original) {
        String text = raw.trim();
        Double percent = parseSalvagedPercent(lastPropertyValue(text, "percent"));
        String confidence = parseSalvagedConfidence(lastPropertyValue(text, "confidence"));
        String reason = parseSalvagedReason(lastPropertyValue(text, "reason"));
        if (percent == null || confidence == null || reason.isBlank()) return original;

        log.info("AI match reply salvaged from malformed JSON");
        try {
            return "{\"percent\":" + percent + ",\"confidence\":\"" + confidence
                    + "\",\"reason\":" + MAPPER.writeValueAsString(reason) + "}";
        } catch (Exception e) {
            throw new IllegalStateException("Could not serialize salvaged AI match reply", e);
        }
    }

    private static String lastPropertyValue(String text, String key) {
        String needle = "\"" + key + "\"";
        int searchFrom = 0;
        int valueStart = -1;
        while (true) {
            int keyStart = text.indexOf(needle, searchFrom);
            if (keyStart < 0) break;
            searchFrom = keyStart + needle.length();
            if (isEscaped(text, keyStart)) continue;
            int colon = searchFrom;
            while (colon < text.length() && Character.isWhitespace(text.charAt(colon))) colon++;
            if (colon >= text.length() || text.charAt(colon) != ':') continue;
            valueStart = colon + 1;
        }
        if (valueStart < 0) return null;
        while (valueStart < text.length() && Character.isWhitespace(text.charAt(valueStart))) valueStart++;
        if (valueStart >= text.length()) return "";

        int end = valueStart;
        if (text.charAt(valueStart) == '"') {
            end++;
            boolean escaped = false;
            while (end < text.length()) {
                char current = text.charAt(end++);
                if (escaped) escaped = false;
                else if (current == '\\') escaped = true;
                else if (current == '"') break;
            }
        } else if ("reason".equals(key)) {
            while (end < text.length() && text.charAt(end) != '\n'
                    && text.charAt(end) != '\r' && text.charAt(end) != '}') end++;
        } else {
            while (end < text.length() && text.charAt(end) != ','
                    && text.charAt(end) != '}' && text.charAt(end) != ']'
                    && !Character.isWhitespace(text.charAt(end))) end++;
        }
        return text.substring(valueStart, end).trim().replaceFirst(",+$", "").trim();
    }

    private static boolean isEscaped(String text, int index) {
        int backslashes = 0;
        for (int i = index - 1; i >= 0 && text.charAt(i) == '\\'; i--) backslashes++;
        return backslashes % 2 != 0;
    }

    private static Double parseSalvagedPercent(String value) {
        if (value == null || !NUMBER.matcher(value).matches()) return null;
        try {
            double percent = Double.parseDouble(value);
            return Double.isFinite(percent) && percent >= 0 && percent <= 100 ? percent : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String parseSalvagedConfidence(String value) {
        if (value == null) return null;
        String confidence = decodeQuotedValue(value);
        if (confidence == null) confidence = value;
        confidence = confidence.trim().toLowerCase(Locale.ROOT);
        return List.of("low", "medium", "high").contains(confidence) ? confidence : null;
    }

    private static String parseSalvagedReason(String value) {
        if (value == null) return "";
        String reason = decodeQuotedValue(value);
        if (reason == null) {
            // Only salvage unquoted values that are recognizable markup-wrapped prose.
            // Any other unquoted text (for example code fragments emitted by a model)
            // must not be passed through to the user as a reason.
            if (!DIV_TAG.matcher(value).find()) return "";
            reason = value;
        }
        return DIV_TAG.matcher(reason).replaceAll("").trim();
    }

    private static String decodeQuotedValue(String value) {
        if (value.length() < 2 || value.charAt(0) != '"' || value.charAt(value.length() - 1) != '"') {
            return null;
        }
        try {
            JsonNode decoded = MAPPER.readTree(value);
            return decoded != null && decoded.isString() ? decoded.asText() : null;
        } catch (Exception e) {
            return value.substring(1, value.length() - 1);
        }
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
