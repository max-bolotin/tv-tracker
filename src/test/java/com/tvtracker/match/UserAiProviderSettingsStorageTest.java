package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class UserAiProviderSettingsStorageTest {
    @TempDir
    Path tempDir;

    @Test
    void storesEncodedKeyPerUserAndNeverReturnsItInSettingsView() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        UserAiProviderSettingsStorage storage =
                new UserAiProviderSettingsStorage(tempDir.resolve("users").toString(), mapper);
        String secret = "test-api-key-never-return-this";
        String encoded = Base64.getEncoder().encodeToString(secret.getBytes(StandardCharsets.UTF_8));
        storage.save("private-user-id", new StoredAiProviderSettings(
                "groq", "test-model", encoded, true, "Connection successful.", Instant.EPOCH));

        UserAiProviderSettingsService service = new UserAiProviderSettingsService(storage, mapper);
        UserAiProviderSettingsService.SettingsView view = service.get("private-user-id");
        Path persisted;
        try (Stream<Path> files = Files.walk(tempDir.resolve("users").resolve("ai-provider-settings"))) {
            persisted = files.filter(Files::isRegularFile).findFirst().orElseThrow();
        }

        assertThat(view.provider()).isEqualTo("groq");
        assertThat(view.model()).isEqualTo("test-model");
        assertThat(view.apiKeyConfigured()).isTrue();
        assertThat(mapper.writeValueAsString(view)).doesNotContain(secret, encoded);
        assertThat(Files.readString(persisted)).contains(encoded).doesNotContain(secret, "private-user-id");
        assertThat(service.providers()).hasSize(10);
    }

    @Test
    void rejectsUnknownProviderWithoutMakingAnyExternalRequest() {
        ObjectMapper mapper = new ObjectMapper();
        UserAiProviderSettingsStorage storage =
                new UserAiProviderSettingsStorage(tempDir.resolve("users").toString(), mapper);
        UserAiProviderSettingsService service = new UserAiProviderSettingsService(storage, mapper);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.saveAndTest("user",
                        new UserAiProviderSettingsService.SaveRequest("unknown", "model", "key")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("supported AI provider");
    }
}
