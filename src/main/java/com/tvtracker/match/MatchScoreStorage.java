package com.tvtracker.match;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

@Service
public class MatchScoreStorage {
    private static final TypeReference<List<MatchCacheEntry>> TYPE = new TypeReference<>() {};

    private final File file;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Autowired
    public MatchScoreStorage(@Value("${app.storage.path:./data/users/}") String storagePath,
                             ObjectMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
        File root = new File(storagePath);
        this.file = storagePath.toLowerCase(java.util.Locale.ROOT).endsWith(".json")
                ? root.toPath().resolveSibling("match-scores.json").toFile()
                : new File(root, "match-scores.json");
        try {
            if (!file.getParentFile().exists()) file.getParentFile().mkdirs();
            if (!file.exists()) mapper.writeValue(file, new ArrayList<>());
        } catch (Exception e) {
            throw new IllegalStateException("Could not initialize match-scores.json", e);
        }
    }

    public MatchScoreStorage(File file, ObjectMapper mapper, Clock clock) {
        this.file = file;
        this.mapper = mapper;
        this.clock = clock;
    }

    public synchronized Optional<MatchCacheEntry> find(String key, Duration ttl) throws IOException {
        Instant now = clock.instant();
        for (MatchCacheEntry entry : load()) {
            if (entry.key().equals(key) && entry.expiresAt().isAfter(now)) return Optional.of(entry);
        }
        return Optional.empty();
    }

    public synchronized void put(MatchCacheEntry entry) throws IOException {
        List<MatchCacheEntry> entries = load();
        entries.removeIf(existing -> existing.key().equals(entry.key()));
        entries.add(entry);
        write(entries);
    }

    public synchronized void removeExpired(Duration ttl) throws IOException {
        List<MatchCacheEntry> entries = load();
        Instant now = clock.instant();
        Iterator<MatchCacheEntry> iterator = entries.iterator();
        while (iterator.hasNext()) {
            if (!iterator.next().expiresAt().isAfter(now)) iterator.remove();
        }
        write(entries);
    }

    public synchronized List<MatchCacheEntry> load() throws IOException {
        if (!file.exists()) return new ArrayList<>();
        List<MatchCacheEntry> entries = mapper.readValue(file, TYPE);
        return entries == null ? new ArrayList<>() : new ArrayList<>(entries);
    }

    private void write(List<MatchCacheEntry> entries) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File temp = new File(parent == null ? "." : parent.getPath(),
                file.getName() + "." + java.util.UUID.randomUUID() + ".tmp");
        mapper.writerWithDefaultPrettyPrinter().writeValue(temp, entries);
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }
}
