package io.copilotlens.parser;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Run: {@code java -cp "out;lib/*" io.copilotlens.parser.AllxParserTest} */
public class AllxParserTest {

    public static void main(String[] args) throws Exception {
        Path home = Files.createTempDirectory("allx");
        try {
            Files.createDirectory(home.resolve("logs"));
            Files.writeString(home.resolve("logs/audit.jsonl"), """
                    {"ts":"2026-01-01T10:00:05Z","type":"llm_request","sessionId":"s","model":"m","inputTokens":100,"outputTokens":10,"durationMs":500}
                    {"ts":"2026-01-01T10:00:06Z","type":"tool_execution","sessionId":"s","tool":"mcp__srv__look_up","outcome":"success"}
                    {"ts":"2026-01-01T10:00:07Z","type":"tool_execution","sessionId":"s","tool":"shell","outcome":"denied"}
                    {"ts":"2026-01-01T10:00:08Z","type":"llm_request","sessionId":"s","model":"m","inputTokens":null,"outputTokens":null}
                    {"ts":"2026-01-01T10:00:09Z","type":"llm_req""");
            Files.writeString(home.resolve("prompt-history.jsonl"), """
                    {"ts":"2026-01-01T10:00:00Z","text":"/clear"}
                    {"ts":"2026-01-01T10:00:01Z","text":"fix the bug"}
                    """);

            List<CopilotRequest> requests = new AllxParser().parse(home);

            check(requests.size() == 2, "one record per llm_request");
            CopilotRequest first = requests.get(0);
            check(first.inputTokens() == 100 && first.outputTokens() == 10, "tokens");
            check("fix the bug".equals(first.promptText()), "prompt goes to the next call");
            check(first.toolsUsed().equals(List.of("mcp:srv/look_up")), "mcp name, denied skipped");
            check(requests.get(1).tokenSource() == CopilotRequest.TokenSource.NONE, "no tokens");
            check(requests.get(1).promptText() == null, "prompt used once");
        } finally {
            try (Stream<Path> paths = Files.walk(home)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        System.out.println("AllxParserTest: OK");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
