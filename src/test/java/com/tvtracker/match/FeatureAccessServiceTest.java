package com.tvtracker.match;

import com.tvtracker.model.CurrentUser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FeatureAccessServiceTest {
    @Test
    void allModeAllowsEveryone() {
        FeatureAccessService access = new FeatureAccessService(true, "ALL");
        assertThat(access.canUse(new CurrentUser("u", null, null, null), Feature.AI_MATCH)).isTrue();
    }

    @Test
    void premiumModeRequiresPremiumPlan() {
        FeatureAccessService access = new FeatureAccessService(true, "PREMIUM");
        assertThat(access.canUse(new CurrentUser("u", null, null, null, UserPlan.FREE),
                Feature.AI_MATCH)).isFalse();
        assertThat(access.canUse(new CurrentUser("u", null, null, null, UserPlan.PREMIUM),
                Feature.AI_MATCH)).isTrue();
    }

    @Test
    void disabledFeatureDeniesAllUsers() {
        FeatureAccessService access = new FeatureAccessService(false, "ALL");
        assertThat(access.canUse(new CurrentUser("u", null, null, null, UserPlan.PREMIUM),
                Feature.AI_MATCH)).isFalse();
    }
}
