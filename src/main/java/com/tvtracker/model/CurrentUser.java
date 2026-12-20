package com.tvtracker.model;

import com.tvtracker.match.UserPlan;

public record CurrentUser(String id, String name, String email, String picture, UserPlan plan) {
    public CurrentUser(String id, String name, String email, String picture) {
        this(id, name, email, picture, UserPlan.FREE);
    }
}
