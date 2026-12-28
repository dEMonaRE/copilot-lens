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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads real token usage written by GitHub Copilot CLI (and the VS Code agent
 * host) to {@code ~/.copilot/session-state/<id>/events.jsonl}.
 *
 * <p>{@code session.shutdown.modelMetrics} is cumulative over the whole file,
 * so each record is the delta to the previous shutdown. Activity after the last
 * shutdown only has request and output counts; its input is unknown (0).
 * A delta is dated at the shutdown that reported it.
 */
public class CopilotCliParser {

    /** A call to a custom-endpoint model ({@code vendor/model}). */
    public record CustomCall(LocalDateTime timestamp, String model) {
        public CustomCall {
            model = CopilotRequest.normalizeModel(model);
        }
    }

    private final List<CustomCall> customCalls = new ArrayList<>();

    /**
     * Custom-endpoint calls seen while parsing. VSCode also logs these, so the
     * caller can drop the duplicate log entries.
     */
    public List<CustomCall> customCalls() { return customCalls; }

    public List<CopilotRequest> parseAll(Path sessionsDir) {
        List<CopilotRequest> out = new ArrayList<>();
        if (!Files.isDirectory(sessionsDir)) return out;
        try (Stream<Path> dirs = Files.list(sessionsDir)) {
            for (Path dir : dirs.sorted().toList()) {
                Path events = dir.resolve("events.jsonl");
                if (!Files.isRegularFile(events)) continue;
                try {
                    out.addAll(parse(events, dir.getFileName().toString()));
                } catch (IOException e) {
                    System.err.println("[cli] skipped " + events + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            System.err.println("[cli] cannot list " + sessionsDir + ": " + e.getMessage());
        }
        return out;
    }

    private static final class Call {
        String model;
        LocalDateTime ts;
        int out;
    }

    /** Prompts typed by the user that are not yet part of a record. */
    private static final class Prompts {
        int count;
        long chars;
    }

    public List<CopilotRequest> parse(Path events, String sessionId) throws IOException {
        List<CopilotRequest> result = new ArrayList<>();
        Map<String, long[]> previous = new HashMap<>();
        Map<String, Double> previousCost = new HashMap<>();
        Map<String, Call> pending = new LinkedHashMap<>();
        String cwd = null;
        List<String> tools = new ArrayList<>();
        Prompts prompts = new Prompts();
        int lineNo = 0;

        // InputStreamReader replaces malformed bytes instead of failing the file.
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                Files.newInputStream(events), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (!line.contains("\"session.start\"") && !line.contains("\"session.shutdown\"")
                        && !line.contains("\"assistant.message\"")
                        && !line.contains("\"tool.execution_start\"")
                        && !line.contains("\"user.message\"")) continue;
                JsonObject event;
                try {
                    event = JsonParser.parseString(line).getAsJsonObject();
                } catch (RuntimeException e) {
                    continue; // half-written last line of a live session
                }
                JsonObject data = object(event, "data");
                String type = string(event, "type");
                if (data == null || type == null) continue;

                if ("session.start".equals(type)) {
                    JsonObject context = object(data, "context");
                    if (context != null) cwd = string(context, "cwd");
                    continue;
                }
                if ("tool.execution_start".equals(type)) {
                    String tool = string(data, "toolName");
                    String server = string(data, "mcpServerName");
                    if (tool != null) tools.add(server == null ? tool : "mcp:" + server + "/" + tool);
                    continue;
                }
                if ("user.message".equals(type)) {
                    // Sub-agent and autopilot messages carry an agentId or a source.
                    String content = string(data, "content");
                    if (content != null && !content.isBlank() && !event.has("agentId")
                            && string(data, "source") == null) {
                        prompts.count++;
                        prompts.chars += content.strip().length();
                    }
                    continue;
                }
                LocalDateTime ts = time(string(event, "timestamp"));
                if (ts == null) continue;

                if ("assistant.message".equals(type)) {
                    String id = string(data, "apiCallId");
                    String key = id != null ? id : "line-" + lineNo;
                    boolean firstMessage = !pending.containsKey(key);
                    Call call = pending.computeIfAbsent(key, k -> new Call());
                    String model = string(data, "model");
                    if (firstMessage && model != null && model.indexOf('/') >= 0) {
                        customCalls.add(new CustomCall(ts, model.substring(model.indexOf('/') + 1)));
                    }
                    if (model != null) call.model = model;
                    call.ts = ts;
                    call.out = Math.max(call.out, (int) number(data, "outputTokens"));
                } else if ("session.shutdown".equals(type)) {
                    JsonObject metrics = object(data, "modelMetrics");
                    // Without metrics the pending calls are all we know about this run.
                    if (metrics == null || metrics.size() == 0) continue;
                    pending.clear();
                    for (Map.Entry<String, JsonElement> e : metrics.entrySet()) {
                        String model = e.getKey();
                        JsonObject m = e.getValue().getAsJsonObject();
                        JsonObject requests = object(m, "requests");
                        JsonObject usage = object(m, "usage");
                        long[] now = {
                                number(requests, "count"),
                                number(usage, "inputTokens"),
                                number(usage, "outputTokens"),
                                number(usage, "cacheReadTokens"),
                                number(usage, "cacheWriteTokens")
                        };
                        double cost = decimal(requests, "cost");
                        long[] before = previous.put(model, now);
                        Double costBefore = previousCost.put(model, cost);
                        // A smaller value means the counters were reset.
                        boolean reset = before == null || now[1] < before[1] || now[2] < before[2];
                        long[] d = new long[now.length];
                        for (int i = 0; i < d.length; i++) {
                            d[i] = Math.max(0, reset ? now[i] : now[i] - before[i]);
                        }
                        double dCost = Math.max(0, reset ? cost : cost - costBefore);
                        if (d[0] == 0 && d[1] == 0 && d[2] == 0) continue;
                        result.add(record(ts, sessionId, cwd, model,
                                clamp(d[1]), clamp(d[2]),
                                new CopilotRequest.Aggregate(clamp(d[0]), d[3], d[4], dCost,
                                        prompts.count, prompts.chars), tools));
                        tools = new ArrayList<>();
                        prompts = new Prompts();
                    }
                }
            }
        }

        addPending(result, pending.values(), sessionId, cwd, tools, prompts);
        return result;
    }

    private void addPending(List<CopilotRequest> result, Iterable<Call> calls,
                            String sessionId, String cwd, List<String> tools, Prompts prompts) {
        record Key(LocalDate day, String model) {}
        Map<Key, List<Call>> groups = new LinkedHashMap<>();
        for (Call c : calls) {
            String model = c.model == null ? "unknown" : c.model;
            groups.computeIfAbsent(new Key(c.ts.toLocalDate(), model), k -> new ArrayList<>()).add(c);
        }
        List<String> remaining = new ArrayList<>(tools);
        groups.forEach((key, list) -> {
            long out = list.stream().mapToLong(c -> c.out).sum();
            result.add(record(list.get(list.size() - 1).ts, sessionId, cwd, key.model(),
                    0, clamp(out), new CopilotRequest.Aggregate(list.size(), 0, 0, 0,
                            prompts.count, prompts.chars),
                    new ArrayList<>(remaining)));
            remaining.clear();
            prompts.count = 0;
            prompts.chars = 0;
        });
    }

    private static CopilotRequest record(LocalDateTime ts, String sessionId, String cwd,
                                         String model, int in, int out,
                                         CopilotRequest.Aggregate aggregate,
                                         List<String> tools) {
        String shortId = sessionId.length() > 8 ? sessionId.substring(0, 8) : sessionId;
        return new CopilotRequest(ts, CopilotRequest.Ide.CLI, "copilot-cli/session", in, out,
                0, "Copilot CLI session " + shortId, cwd, model, null, null,
                CopilotRequest.TokenSource.REPORTED, sessionId, null, null, null, tools, aggregate);
    }

    private static LocalDateTime time(String iso) {
        if (iso == null) return null;
        try {
            return LocalDateTime.ofInstant(Instant.parse(iso), ZoneId.systemDefault());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        JsonElement e = parent == null ? null : parent.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static String string(JsonObject parent, String key) {
        JsonElement e = parent.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static long number(JsonObject parent, String key) {
        return (long) decimal(parent, key);
    }

    private static double decimal(JsonObject parent, String key) {
        JsonElement e = parent == null ? null : parent.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()
                ? e.getAsDouble() : 0;
    }

    private static int clamp(long value) {
        return (int) Math.min(Integer.MAX_VALUE, value);
    }
}
