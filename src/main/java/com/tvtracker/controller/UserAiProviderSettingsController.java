package com.tvtracker.controller;

import com.tvtracker.match.UserAiProviderSettingsService;
import com.tvtracker.security.CurrentUserContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ai-provider-settings")
public class UserAiProviderSettingsController {
    private final UserAiProviderSettingsService settingsService;

    public UserAiProviderSettingsController(UserAiProviderSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping
    public SettingsPage get() throws java.io.IOException {
        String userId = CurrentUserContext.currentUserId();
        return new SettingsPage(settingsService.providers().stream()
                .map(provider -> new ProviderChoice(provider.id(), provider.label())).toList(),
                settingsService.get(userId));
    }

    @PutMapping
    public UserAiProviderSettingsService.SaveResult save(
            @RequestBody UserAiProviderSettingsService.SaveRequest request) throws java.io.IOException {
        try {
            return settingsService.saveAndTest(CurrentUserContext.currentUserId(), request);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping
    public ResponseEntity<Void> clear() throws java.io.IOException {
        settingsService.clear(CurrentUserContext.currentUserId());
        return ResponseEntity.noContent().build();
    }

    public record SettingsPage(java.util.List<ProviderChoice> providers,
                               UserAiProviderSettingsService.SettingsView settings) {}

    public record ProviderChoice(String id, String label) {}
}
