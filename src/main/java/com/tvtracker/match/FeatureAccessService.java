package com.tvtracker.match;

import com.tvtracker.model.CurrentUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Set;

@Service
public class FeatureAccessService {
    private final boolean enabled;
    private final String mode;

    public FeatureAccessService(
            @Value("${features.ai-match.enabled:true}") boolean enabled,
            @Value("${features.ai-match.mode:ALL}") String mode) {
        this.enabled = enabled;
        String normalizedMode = mode == null ? "" : mode.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ALL", "PREMIUM").contains(normalizedMode)) {
            throw new IllegalArgumentException("Invalid features.ai-match.mode; expected ALL or PREMIUM");
        }
        this.mode = normalizedMode;
    }

    public boolean canUse(CurrentUser user, Feature feature) {
        if (feature != Feature.AI_MATCH || !enabled) return false;
        if ("ALL".equals(mode)) return true;
        // TODO: Resolve plans from stored user data, not OAuth attributes, before PREMIUM mode is used.
        UserPlan plan = user == null || user.plan() == null ? UserPlan.FREE : user.plan();
        return plan == UserPlan.PREMIUM;
    }
}
