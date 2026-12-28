package io.copilotlens.parser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class VsCodeChatParserTest {

    public static void main(String[] args) throws Exception {
        Path user = Files.createTempDirectory("chat-test");
        Path dir = Files.createDirectories(user.resolve("workspaceStorage/abc/chatSessions"));
        Path session = dir.resolve("s1.jsonl");
        // Array-indexed updates and truncating appends must keep earlier turns.
        Files.writeString(session, String.join("\n",
                "{\"kind\":0,\"v\":{\"sessionId\":\"s1\",\"requests\":[]}}",
                "{\"kind\":2,\"k\":[\"requests\"],\"v\":[{\"timestamp\":1750000000000,"
                        + "\"modelId\":\"customendpoint/x/m1\",\"message\":{\"text\":\"hi\"},\"response\":[]}]}",
                "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[{\"value\":\"draft\"}]}",
                "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"i\":0,\"v\":[{\"value\":\"final\"}]}",
                "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[" + tool("copilot_readFile", "internal", "Built-In")
                        + "," + tool("copilot_readFile", "internal", "Built-In")
                        + "," + tool("mcp_x_query", "mcp", "microsoft/playwright-mcp") + "]}",
                "{\"kind\":1,\"k\":[\"requests\",0,\"promptTokens\"],\"v\":500}",
                "{\"kind\":1,\"k\":[\"requests\",0,\"completionTokens\"],\"v\":40}",
                "{\"kind\":1,\"k\":[\"requests\",0,\"result\"],\"v\":{\"metadata\":{\"toolCallRounds\":["
                        + "{\"timestamp\":1750000001000,\"modelId\":\"m1\"},"
                        + "{\"timestamp\":1750000002000,\"modelId\":\"m1\"}]}}}",
                "{\"kind\":1,\"k\":[\"requ"));

        Files.writeString(dir.getParent().resolve("workspace.json"),
                "{\"folder\":\"file:///c%3A/dev/my%20app\"}");

        List<Path> found = VsCodeChatParser.findSessions(user);
        check(found.equals(List.of(session)), "found " + found);

        List<CopilotRequest> requests = new VsCodeChatParser(1_000_000).parse(session);
        check(requests.size() == 2, "one record per round: " + requests.size());
        CopilotRequest first = requests.get(0);
        CopilotRequest last = requests.get(1);
        check(first.inputTokens() == 0 && first.outputTokens() == 0
                        && last.tokenSource() == CopilotRequest.TokenSource.TURN_TOTAL,
                "tool round is covered by the turn total");
        var report = new io.copilotlens.analyzer.StatsAggregator().aggregate(requests);
        check(report.maxOutputTokens() == 0 && report.avgOutputTokens() == 20,
                "turn total is not a single-call output: " + report.avgOutputTokens());
        check(last.inputTokens() == 500 && last.outputTokens() == 40, "turn tokens on last record");
        check("m1".equals(last.model()), "model " + last.model());
        check("my app".equals(last.workspaceHint()), "workspace " + last.workspaceHint());
        check("hi".equals(last.promptText()) && "final".equals(last.responseText()),
                "text " + last.responseText());
        check(last.toolsUsed().size() == 3, "every call counts: " + last.toolsUsed());
        check(io.copilotlens.detector.McpScanner.invocations(requests)
                .equals(java.util.Map.of("microsoftplaywrightmcp", 1)), "mcp calls " + last.toolsUsed());
        check("allianz-coder".equals(CopilotRequest.normalizeModel("Allianz1234/allianz-coder")),
                "vendor prefix merged");

        try (var files = Files.walk(user)) {
            files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
        System.out.println("VsCodeChatParserTest OK");
    }

    private static String tool(String id, String type, String label) {
        return "{\"kind\":\"toolInvocationSerialized\",\"toolId\":\"" + id
                + "\",\"source\":{\"type\":\"" + type + "\",\"label\":\"" + label + "\"}}";
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
