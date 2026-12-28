package io.copilotlens.parser;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads the usage of the allx CLI from {@code ~/.allx}: one record per
 * {@code llm_request} of {@code logs/audit*.jsonl}, the tools run after it, and
 * the typed prompts of {@code prompt-history.jsonl}.
 */
public class AllxParser {

    public static final String ENDPOINT = "allx";

    private static final class Call {
        LocalDateTime ts;
        String sessionId;
        String model;
        int in;
        int out;
        Integer latencyMs;
        String prompt;
        final List<String> tools = new ArrayList<>();
    }

    private record Prompt(LocalDateTime ts, String text) {}

    public List<CopilotRequest> parse(Path home) {
        List<Call> calls = new ArrayList<>();
        Path logs = home.resolve("logs");
        if (Files.isDirectory(logs)) {
            try (Stream<Path> files = Files.list(logs)) {
                for (Path file : files.filter(AllxParser::isAuditLog).sorted().toList()) {
                    readAudit(file, calls);
                }
            } catch (IOException e) {
                System.err.println("[allx] cannot read " + logs + ": " + e.getMessage());
            }
        }
        calls.sort(Comparator.comparing(c -> c.ts));
        attachPrompts(home.resolve("prompt-history.jsonl"), calls);

        List<CopilotRequest> result = new ArrayList<>(calls.size());
        for (Call c : calls) {
            boolean tokens = c.in > 0 || c.out > 0;
            result.add(new CopilotRequest(c.ts, CopilotRequest.Ide.CLI, ENDPOINT, c.in, c.out,
                    0, "allx session", null, c.model, ENDPOINT, c.latencyMs,
                    tokens ? CopilotRequest.TokenSource.REPORTED : CopilotRequest.TokenSource.NONE,
                    c.sessionId, null, c.prompt, null, c.tools));
        }
        return result;
    }

    private static boolean isAuditLog(Path file) {
        String name = file.getFileName().toString();
        return name.startsWith("audit") && name.endsWith(".jsonl");
    }

    private void readAudit(Path file, List<Call> calls) throws IOException {
        Map<String, Call> lastOfSession = new HashMap<>();
        for (JsonObject o : objects(file)) {
            String type = string(o, "type");
            String session = string(o, "sessionId");
            if ("llm_request".equals(type)) {
                Call c = new Call();
                c.ts = time(string(o, "ts"));
                if (c.ts == null) continue;
                c.sessionId = session;
                c.model = string(o, "model");
                c.in = number(o, "inputTokens");
                c.out = number(o, "outputTokens");
                int duration = number(o, "durationMs");
                c.latencyMs = duration > 0 ? duration : null;
                calls.add(c);
                lastOfSession.put(session, c);
            } else if ("tool_execution".equals(type) && !"denied".equals(string(o, "outcome"))) {
                Call c = lastOfSession.get(session);
                String tool = string(o, "tool");
                if (c != null && tool != null) c.tools.add(toolName(tool));
            }
        }
    }

    /** {@code mcp__server__tool} becomes {@code mcp:server/tool}. */
    private static String toolName(String tool) {
        String[] parts = tool.split("__", 3);
        return parts.length == 3 && "mcp".equals(parts[0]) ? "mcp:" + parts[1] + "/" + parts[2] : tool;
    }

    /** The history has no session id, so a prompt goes to the next free call. */
    private void attachPrompts(Path history, List<Call> calls) {
        if (!Files.isRegularFile(history)) return;
        List<Prompt> prompts = new ArrayList<>();
        try {
            for (JsonObject o : objects(history)) {
                LocalDateTime ts = time(string(o, "ts"));
                String text = string(o, "text");
                // Slash commands are handled by allx itself and never reach the model.
                if (ts != null && text != null && !text.isBlank() && !text.startsWith("/")) {
                    prompts.add(new Prompt(ts, text));
                }
            }
        } catch (IOException e) {
            System.err.println("[allx] cannot read " + history + ": " + e.getMessage());
        }
        prompts.sort(Comparator.comparing(Prompt::ts));
        int next = 0;
        for (Prompt p : prompts) {
            while (next < calls.size() && calls.get(next).ts.isBefore(p.ts())) next++;
            if (next == calls.size()) break;
            calls.get(next++).prompt = p.text();
        }
    }

    private static List<JsonObject> objects(Path file) throws IOException {
        List<JsonObject> out = new ArrayList<>();
        // InputStreamReader replaces malformed bytes instead of failing the file.
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                Files.newInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                try {
                    out.add(JsonParser.parseString(line).getAsJsonObject());
                } catch (RuntimeException e) {
                    // half-written last line of a live session
                }
            }
        }
        return out;
    }

    private static LocalDateTime time(String iso) {
        if (iso == null) return null;
        try {
            return LocalDateTime.ofInstant(Instant.parse(iso), ZoneId.systemDefault());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static int number(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()
                ? e.getAsInt() : 0;
    }
}
