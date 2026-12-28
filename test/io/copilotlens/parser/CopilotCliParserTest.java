package io.copilotlens.parser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * java -cp "out;lib/*" io.copilotlens.parser.CopilotCliParserTest
 * (compile this file into out/ first).
 */
public class CopilotCliParserTest {

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempFile("copilot-cli-", ".jsonl");
        try {
            Files.writeString(tmp, String.join("\n",
                    "{\"type\":\"user.message\",\"data\":{\"content\":\"hello\"}}",
                    "{\"type\":\"user.message\",\"data\":{\"content\":\"go on\",\"source\":\"autopilot\"}}",
                    "{\"type\":\"user.message\",\"agentId\":\"x\",\"data\":{\"content\":\"sub task\"}}",
                    message("a", 100, "01:00"),
                    shutdown("01:10", 1, 1000, 100, 600),
                    // counters are cumulative: the second run adds 2 requests
                    message("b", 40, "02:00"),
                    shutdown("02:10", 3, 3000, 250, 2000),
                    // still open: two chunks of one call, then another call
                    message("c", 7, "03:00"),
                    message("c", 7, "03:00"),
                    message("d", 3, "03:01"),
                    "{\"type\":\"tool.execution_start\",\"data\":{\"toolName\":\"query\","
                            + "\"mcpServerName\":\"postgres-mcp\"}}",
                    "{\"type\":\"assistant.message\",\"data\":{"));

            List<CopilotRequest> r = new CopilotCliParser().parse(tmp, "session-1");

            check(r.size() == 3, "records: " + r.size());
            check(r.get(0).requestCount() == 1 && r.get(0).inputTokens() == 1000, "first " + r.get(0));
            check(r.get(0).aggregate().prompts() == 1 && r.get(0).aggregate().promptChars() == 5,
                    "human prompts only " + r.get(0).aggregate());
            check(r.get(1).requestCount() == 2 && r.get(1).inputTokens() == 2000
                    && r.get(1).outputTokens() == 150
                    && r.get(1).aggregate().cacheReadTokens() == 1400, "delta " + r.get(1));
            check(r.get(2).requestCount() == 2 && r.get(2).inputTokens() == 0
                    && r.get(2).outputTokens() == 10, "open tail " + r.get(2));
            check(r.get(2).toolsUsed().equals(List.of("mcp:postgres-mcp/query")),
                    "tools " + r.get(2).toolsUsed());
            System.out.println("CopilotCliParserTest OK");
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String message(String callId, int out, String time) {
        return "{\"type\":\"assistant.message\",\"timestamp\":\"2026-01-05T" + time
                + ":00Z\",\"data\":{\"model\":\"m1\",\"apiCallId\":\"" + callId
                + "\",\"outputTokens\":" + out + "}}";
    }

    private static String shutdown(String time, int count, int in, int out, int cached) {
        return "{\"type\":\"session.shutdown\",\"timestamp\":\"2026-01-05T" + time
                + ":00Z\",\"data\":{\"modelMetrics\":{\"m1\":{\"requests\":{\"count\":" + count
                + ",\"cost\":1},\"usage\":{\"inputTokens\":" + in + ",\"outputTokens\":" + out
                + ",\"cacheReadTokens\":" + cached + "}}}}}";
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
