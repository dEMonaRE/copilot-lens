package io.copilotlens.analyzer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import io.copilotlens.parser.CopilotRequest;
import io.copilotlens.parser.LogParser;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Parsed requests per log file, stored as JSON. A file whose size and
 * modification time are unchanged is not parsed again; a changed or rotated
 * file is parsed in full and replaces its old entry, so nothing is counted
 * twice. Entries of files that no longer exist are dropped on save.
 */
public class LogCache {

    /** Bump when a parser change makes cached records wrong. */
    private static final int VERSION = 7;

    private record Entry(long size, long mtime, List<CopilotRequest> requests) {}

    private record Content(int version, Map<String, Entry> files) {}

    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(LocalDateTime.class, new TypeAdapter<LocalDateTime>() {
                @Override public void write(JsonWriter out, LocalDateTime value) throws IOException {
                    out.value(value.toString());
                }
                @Override public LocalDateTime read(JsonReader in) throws IOException {
                    return LocalDateTime.parse(in.nextString());
                }
            }.nullSafe())
            .create();

    private final Path file;
    private final Map<String, Entry> files = new HashMap<>();
    private boolean dirty;

    public LogCache(Path file) {
        this.file = file;
        if (!Files.isRegularFile(file)) return;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Content content = GSON.fromJson(reader, Content.class);
            if (content != null && content.version() == VERSION && content.files() != null) {
                files.putAll(content.files());
            }
        } catch (IOException | RuntimeException e) {
            // An unreadable cache (including the old format) is simply rebuilt.
            dirty = true;
        }
    }

    public List<CopilotRequest> parse(Path log, LogParser parser) throws Exception {
        String key = log.toAbsolutePath().toString();
        long size = Files.size(log);
        long mtime = Files.getLastModifiedTime(log).toMillis();
        Entry entry = files.get(key);
        if (entry != null && entry.size() == size && entry.mtime() == mtime) {
            return entry.requests();
        }
        List<CopilotRequest> requests = parser.parse(log);
        files.put(key, new Entry(size, mtime, requests));
        dirty = true;
        return requests;
    }

    public void save() {
        if (files.keySet().removeIf(path -> !Files.exists(Path.of(path)))) dirty = true;
        if (!dirty) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), "cache-", ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(new Content(VERSION, files), writer);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
        } catch (IOException e) {
            System.err.println("[cache] not saved: " + e.getMessage());
        }
    }
}
