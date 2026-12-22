package com.tvtracker.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

public final class RatingAspects {
    private static final Set<String> KEYS = Set.of(
            "story", "pacing", "characters", "world", "tone", "fidelity");

    private RatingAspects() {}

    public static Map<String, Integer> copyAndValidate(Map<String, Integer> aspects) {
        if (aspects == null || aspects.isEmpty()) {
            return null;
        }
        Map<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : aspects.entrySet()) {
            String key = entry.getKey();
            Integer value = entry.getValue();
            if (key == null || !KEYS.contains(key)) {
                throw new IllegalArgumentException("Unknown rating aspect: " + key);
            }
            if (value == null || value < 1 || value > 3) {
                throw new IllegalArgumentException("Rating aspect values must be 1, 2, or 3");
            }
            copy.put(key, value);
        }
        return copy;
    }

    public static Map<String, Integer> fromJson(JsonNode node, String path) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException(path + " must be an object or null");
        }
        Map<String, Integer> aspects = new LinkedHashMap<>();
        for (String key : node.propertyNames()) {
            JsonNode valueNode = node.get(key);
            if (!KEYS.contains(key)) {
                throw new IllegalArgumentException(path + " contains unknown key '" + key + "'");
            }
            if (valueNode == null || !valueNode.isIntegralNumber()
                    || !valueNode.canConvertToInt()
                    || valueNode.asInt() < 1 || valueNode.asInt() > 3) {
                throw new IllegalArgumentException(path + "." + key + " must be 1, 2, or 3");
            }
            aspects.put(key, valueNode.asInt());
        }
        return aspects;
    }
}
