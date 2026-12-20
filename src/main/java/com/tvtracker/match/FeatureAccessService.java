package com.tvtracker.match;

import com.tvtracker.model.CurrentUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class FeatureAccessService {
    private final boolean enabled;
    private final String mode;

    public FeatureAccessService(
            @Value("${features.ai-match.enabled:true}") boolean enabled,
            @Value("${features.ai-match.mode:ALL}") String mode) {
        this.enabled = enabled;
        this.mode = mode == null ? "ALL" : mode.trim().toUpperCase();
    }

    public boolean canUse(CurrentUser user, Feature feature) {
        if (feature != Feature.AI_MATCH || !enabled) return false;
        if ("ALL".equals(mode)) return true;
        if (!"PREMIUM".equals(mode)) return true;
        UserPlan plan = user == null || user.plan() == null ? UserPlan.FREE : user.plan();
        return plan == UserPlan.PREMIUM;
    }
}
