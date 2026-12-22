package com.tvtracker.match;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.JacksonException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
public class UserAiProviderSettingsStorage {
    private static final Logger log = LoggerFactory.getLogger(UserAiProviderSettingsStorage.class);
    private final Path settingsDirectory;
    private final ObjectMapper mapper;

    public UserAiProviderSettingsStorage(
            @Value("${app.storage.path:./data/users/}") String storagePath,
            ObjectMapper mapper) {
        Path configuredPath = Path.of(storagePath).toAbsolutePath().normalize();
        Path root = storagePath.toLowerCase(java.util.Locale.ROOT).endsWith(".json")
                ? configuredPath.getParent() : configuredPath;
        this.settingsDirectory = (root == null ? Path.of(".").toAbsolutePath() : root)
                .resolve("ai-provider-settings");
        this.mapper = mapper;
    }

    public synchronized Optional<StoredAiProviderSettings> load(String userId) throws IOException {
        Path file = resolveFile(userId);
        if (!Files.exists(file)) return Optional.empty();
        try {
            return Optional.ofNullable(mapper.readValue(file.toFile(), StoredAiProviderSettings.class));
        } catch (JacksonException e) {
            log.warn("Ignoring malformed AI provider settings file {}", file, e);
            return Optional.empty();
        }
    }

    public synchronized void save(String userId, StoredAiProviderSettings settings) throws IOException {
        Files.createDirectories(settingsDirectory);
        Path file = resolveFile(userId);
        Path temporary = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), settings);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public synchronized void delete(String userId) throws IOException {
        Files.deleteIfExists(resolveFile(userId));
    }

    private Path resolveFile(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("A signed-in user is required");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(userId.getBytes(StandardCharsets.UTF_8));
            return settingsDirectory.resolve(HexFormat.of().formatHex(digest) + ".json");
        } catch (Exception e) {
            throw new IllegalStateException("Could not derive settings file name", e);
        }
    }
}
