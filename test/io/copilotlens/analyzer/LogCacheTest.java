package io.copilotlens.analyzer;

import io.copilotlens.parser.CopilotRequest;
import io.copilotlens.parser.LogParser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** java -cp out:lib/gson-2.11.0.jar io.copilotlens.analyzer.LogCacheTest */
public class LogCacheTest {

    private static int parses = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("copilot-lens-cache-");
        Path log = dir.resolve("a.log");
        Path cacheFile = dir.resolve("cache.json");
        // One record per line, with quotes and braces that broke the old format.
        LogParser parser = new LogParser() {
            @Override public List<CopilotRequest> parse(Path file) throws Exception {
                parses++;
                List<CopilotRequest> out = new ArrayList<>();
                for (String line : Files.readAllLines(file)) {
                    out.add(CopilotRequest.proxy(LocalDateTime.of(2026, 1, 1, 10, 0),
                            CopilotRequest.Ide.VSCODE, "/x", "m", null, null, line));
                }
                return out;
            }
            @Override public CopilotRequest.Ide ide() { return CopilotRequest.Ide.VSCODE; }
        };
        try {
            Files.writeString(log, "say \"hi\" }\n");
            LogCache cache = new LogCache(cacheFile);
            List<CopilotRequest> first = cache.parse(log, parser);
            cache.save();

            List<CopilotRequest> again = new LogCache(cacheFile).parse(log, parser);
            check(parses == 1, "unchanged file must come from the cache");
            check(again.equals(first), "records survive the round trip");

            Files.writeString(log, "next\n", StandardOpenOption.APPEND);
            cache = new LogCache(cacheFile);
            check(cache.parse(log, parser).size() == 2, "changed file replaces its entry");
            cache.save();

            Files.writeString(cacheFile, "{not json");
            check(new LogCache(cacheFile).parse(log, parser).size() == 2, "broken cache is rebuilt");
            System.out.println("LogCacheTest OK");
        } finally {
            Files.deleteIfExists(log);
            Files.deleteIfExists(cacheFile);
            Files.deleteIfExists(dir);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
