package io.copilotlens.parser;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads VS Code chat sessions ({@code chatSessions/<id>.jsonl} or the older
 * {@code .json}).
 *
 * <p>Each tool-call round of a turn is one LLM call and becomes one record.
 * VS Code stores tokens per turn, not per round: {@code promptTokens} is the
 * prompt of the last call and {@code completionTokens} is the output of the
 * whole turn. Both go on the turn's last record, together with the prompt and
 * response text; the input total is therefore a lower bound.
 *
 * <p>A {@code .jsonl} file is a patch log: {@code kind 0} is a snapshot,
 * {@code kind 1} sets the value at path {@code k}, {@code kind 2} appends to
 * the array at {@code k} after truncating it to {@code i} when given.
 */
public class VsCodeChatParser implements LogParser {

    public static final String PROVIDER = "vscode-chat";
    private static final String ENDPOINT = "vscode/chat/session";
    private static final int MAX_TEXT_LENGTH = 10_000;

    private final long maxBytes;

    public VsCodeChatParser(long maxBytes) {
        this.maxBytes = maxBytes;
    }

    /** Session files of all workspaces and of windows without a folder. */
    public static List<Path> findSessions(Path userDir) {
        List<Path> dirs = new ArrayList<>();
        dirs.add(userDir.resolve("globalStorage").resolve("emptyWindowChatSessions"));
        for (Path workspace : list(userDir.resolve("workspaceStorage"))) {
            dirs.add(workspace.resolve("chatSessions"));
        }
        List<Path> sessions = new ArrayList<>();
        for (Path dir : dirs) {
            for (Path file : list(dir)) {
                String name = file.getFileName().toString();
                if (name.endsWith(".jsonl") || (name.endsWith(".json")
                        && !Files.exists(file.resolveSibling(name + "l")))) {
                    sessions.add(file);
                }
            }
        }
        sessions.sort(null);
        return sessions;
    }

    private static List<Path> list(Path dir) {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            stream.forEach(out::add);
        } catch (IOException e) {
            System.err.println("[chat] cannot list " + dir + ": " + e.getMessage());
        }
        return out;
    }

    @Override
    public CopilotRequest.Ide ide() {
        return CopilotRequest.Ide.VSCODE;
    }

    @Override
    public List<CopilotRequest> parse(Path file) throws IOException {
        if (Files.size(file) > maxBytes) {
            System.err.println("[chat] skipped (larger than chatsession.maxBytes): " + file);
            return List.of();
        }
        JsonObject state = file.toString().endsWith(".jsonl") ? replay(file) : object(read(file));
        List<CopilotRequest> out = new ArrayList<>();
        if (state == null) return out;

        String fileName = file.getFileName().toString();
        String sessionId = string(state, "sessionId");
        if (sessionId == null) sessionId = fileName.substring(0, fileName.lastIndexOf('.'));
        String title = string(state, "customTitle");
        // workspaceStorage/<hash>/chatSessions/<file>
        Path parent = file.toAbsolutePath().getParent().getParent();
        String workspace = parent == null ? null : workspaceName(parent);

        for (JsonElement turn : array(state, "requests")) {
            addTurn(out, object(turn), sessionId, title, workspace);
        }
        return out;
    }

    private void addTurn(List<CopilotRequest> out, JsonObject turn, String sessionId,
                         String title, String workspace) {
        if (turn == null) return;
        long turnTime = number(turn, "timestamp");
        if (turnTime <= 0) return;

        String prompt = messageText(object(turn.get("message")));
        JsonArray response = array(turn, "response");
        String answer = responseText(response);
        List<String> tools = toolNames(response);
        int in = tokens(turn, "promptTokens");
        int output = tokens(turn, "completionTokens");
        JsonObject metadata = object(child(object(turn.get("result")), "metadata"));
        JsonArray rounds = array(metadata, "toolCallRounds");
        if (in == 0 && output == 0 && rounds.isEmpty()
                && prompt == null && answer == null && tools.isEmpty()) {
            return;
        }

        String agent = string(object(turn.get("agent")), "id");
        String turnModel = shortName(string(turn, "modelId"));
        int calls = Math.max(1, rounds.size());
        // Tool use without recorded rounds still means several calls.
        boolean multiCall = calls > 1 || (rounds.isEmpty() && !tools.isEmpty());
        boolean reported = in > 0 || output > 0;
        CopilotRequest.TokenSource source = !reported ? CopilotRequest.TokenSource.NONE
                : multiCall ? CopilotRequest.TokenSource.TURN_TOTAL
                : CopilotRequest.TokenSource.REPORTED;
        for (int i = 0; i < calls; i++) {
            JsonObject round = i < rounds.size() ? object(rounds.get(i)) : null;
            long roundTime = round == null ? 0 : number(round, "timestamp");
            String model = shortName(string(round, "modelId"));
            if (model == null) model = turnModel;
            LocalDateTime ts = LocalDateTime.ofInstant(Instant.ofEpochMilli(roundTime > 0 ? roundTime : turnTime),
                    ZoneId.systemDefault());
            if (i < calls - 1) {
                out.add(new CopilotRequest(ts, CopilotRequest.Ide.VSCODE, ENDPOINT, 0, 0, 0,
                        "VS Code chat tool round", workspace, model, PROVIDER, null,
                        source, sessionId, agent, null, null, null));
            } else {
                out.add(new CopilotRequest(ts, CopilotRequest.Ide.VSCODE, ENDPOINT, in, output,
                        tools.size(), title != null ? title : truncate(prompt), workspace, model,
                        PROVIDER, null, source, sessionId, agent, truncate(prompt), truncate(answer), tools));
            }
        }
    }

    /** The folder name from {@code workspace.json}; windows without a folder have none. */
    private static String workspaceName(Path storageDir) {
        Path meta = storageDir.resolve("workspace.json");
        if (!Files.isRegularFile(meta)) return null;
        try {
            JsonObject json = object(read(meta));
            String uri = string(json, "folder");
            if (uri == null) uri = string(json, "workspace");
            if (uri == null) return null;
            String path = URLDecoder.decode(uri.replace("+", "%2B"), StandardCharsets.UTF_8)
                    .replaceAll("/+$", "");
            return path.substring(path.lastIndexOf('/') + 1).replaceAll("\\.code-workspace$", "");
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    // ---- patch replay ----

    private JsonObject replay(Path file) throws IOException {
        JsonObject state = null;
        // InputStreamReader replaces malformed bytes instead of failing the file.
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                Files.newInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                JsonObject patch;
                try {
                    patch = object(JsonParser.parseString(line));
                } catch (RuntimeException e) {
                    continue; // blank or half-written line
                }
                if (patch == null) continue;
                long kind = number(patch, "kind");
                if (kind == 0) {
                    state = object(patch.get("v"));
                } else if (state != null && (kind == 1 || kind == 2)) {
                    apply(state, patch, kind == 2);
                }
            }
        }
        return state;
    }

    private static void apply(JsonObject state, JsonObject patch, boolean append) {
        JsonArray path = array(patch, "k");
        if (path.isEmpty()) return;
        JsonElement value = patch.has("v") ? patch.get("v") : JsonNull.INSTANCE;

        JsonElement target = state;
        for (int i = 0; i < path.size() - 1; i++) {
            target = child(target, path.get(i));
            if (target == null) return;
        }
        JsonElement last = path.get(path.size() - 1);

        if (append) {
            JsonElement existing = child(target, last);
            JsonArray array;
            if (existing != null && existing.isJsonArray()) {
                array = existing.getAsJsonArray();
            } else if (target.isJsonObject()) {
                array = new JsonArray();
                target.getAsJsonObject().add(last.getAsString(), array);
            } else {
                return;
            }
            if (patch.has("i")) {
                int keep = (int) number(patch, "i");
                while (array.size() > keep) array.remove(array.size() - 1);
            }
            if (value.isJsonArray()) array.addAll(value.getAsJsonArray());
        } else if (target.isJsonObject()) {
            target.getAsJsonObject().add(last.getAsString(), value);
        } else if (target.isJsonArray()) {
            JsonArray array = target.getAsJsonArray();
            int index = last.getAsInt();
            if (index < array.size()) array.set(index, value);
            else array.add(value);
        }
    }

    private static JsonElement child(JsonElement parent, JsonElement key) {
        if (parent.isJsonObject()) return parent.getAsJsonObject().get(key.getAsString());
        if (parent.isJsonArray() && key.getAsJsonPrimitive().isNumber()) {
            JsonArray array = parent.getAsJsonArray();
            int index = key.getAsInt();
            return index >= 0 && index < array.size() ? array.get(index) : null;
        }
        return null;
    }

    // ---- turn content ----

    private static String messageText(JsonObject message) {
        String text = string(message, "text");
        if (text != null && !text.isEmpty()) return text;
        StringBuilder sb = new StringBuilder();
        for (JsonElement part : array(message, "parts")) {
            append(sb, string(object(part), "text"));
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String responseText(JsonArray response) {
        StringBuilder sb = new StringBuilder();
        for (JsonElement element : response) {
            JsonObject part = object(element);
            append(sb, string(part, "value"));
            if ("toolInvocationSerialized".equals(string(part, "kind"))) {
                append(sb, string(object(part.get("invocationMessage")), "value"));
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** One entry per tool call; MCP calls are written as {@code mcp:<server>/<tool>}. */
    private static List<String> toolNames(JsonArray response) {
        List<String> tools = new ArrayList<>();
        for (JsonElement element : response) {
            JsonObject part = object(element);
            if (!"toolInvocationSerialized".equals(string(part, "kind"))) continue;
            String name = string(part, "toolId");
            if (name == null) continue;
            JsonObject source = object(part.get("source"));
            tools.add("mcp".equals(string(source, "type"))
                    ? "mcp:" + string(source, "label") + "/" + name : name);
        }
        return tools;
    }

    private static void append(StringBuilder sb, String text) {
        // Stop collecting once truncate() would cut anyway.
        if (text == null || text.isEmpty() || sb.length() > MAX_TEXT_LENGTH) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(text);
    }

    private static String truncate(String s) {
        if (s == null || s.length() <= MAX_TEXT_LENGTH) return s;
        return s.substring(0, MAX_TEXT_LENGTH) + "\n...(truncated)";
    }

    private static String shortName(String modelId) {
        return modelId == null ? null : modelId.substring(modelId.lastIndexOf('/') + 1);
    }

    private static int tokens(JsonObject turn, String key) {
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, number(turn, key)));
    }

    // ---- lenient JSON access ----

    private static JsonElement read(Path file) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                Files.newInputStream(file), StandardCharsets.UTF_8))) {
            return JsonParser.parseReader(reader);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonObject object(JsonElement e) {
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static JsonElement child(JsonObject parent, String key) {
        return parent == null ? null : parent.get(key);
    }

    private static JsonArray array(JsonObject parent, String key) {
        JsonElement e = child(parent, key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
    }

    private static String string(JsonObject parent, String key) {
        JsonElement e = child(parent, key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static long number(JsonObject parent, String key) {
        JsonElement e = child(parent, key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()
                ? e.getAsLong() : 0;
    }
}
