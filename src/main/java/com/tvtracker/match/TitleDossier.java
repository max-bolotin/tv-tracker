package com.tvtracker.match;

import java.time.Instant;
import java.util.List;

public record TitleDossier(
        String key,
        String mediaType,
        long tmdbId,
        String promptVersion,
        Instant generatedAt,
        String knowledge,
        String oneLine,
        List<String> tags,
        Scales scales,
        String audienceSkew,
        Adaptation adaptation,
        List<ReceptionPoint> praisedFor,
        List<ReceptionPoint> criticizedFor,
        List<String> polarizing,
        String lovesItIf,
        String bouncesOffIf
) {
    public TitleDossier {
        tags = tags == null ? List.of() : List.copyOf(tags);
        scales = scales == null ? Scales.empty() : scales;
        adaptation = adaptation == null ? Adaptation.empty() : adaptation;
        praisedFor = praisedFor == null ? List.of() : List.copyOf(praisedFor);
        criticizedFor = criticizedFor == null ? List.of() : List.copyOf(criticizedFor);
        polarizing = polarizing == null ? List.of() : List.copyOf(polarizing);
    }

    public record Scales(Integer pace, Integer darkness, Integer humor, Integer complexity,
                         Integer worldbuilding, Integer characterFocus, Integer violence, Integer romance) {
        public static Scales empty() {
            return new Scales(null, null, null, null, null, null, null, null);
        }
    }

    public record Adaptation(Boolean isAdaptation, String source, String fidelityIssue) {
        public static Adaptation empty() {
            return new Adaptation(null, "", "unknown");
        }
    }

    public record ReceptionPoint(String point, String who) {}
}
