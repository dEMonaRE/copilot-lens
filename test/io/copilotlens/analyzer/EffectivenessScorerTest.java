package io.copilotlens.analyzer;

import io.copilotlens.parser.CopilotRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

public class EffectivenessScorerTest {

    public static void main(String[] args) {
        // Using every configured server is not enough below 10 servers.
        check(mcpScore(3, 3) == 6, "3 of 3: " + mcpScore(3, 3));
        check(mcpScore(15, 10) == 20, "10 of 15: " + mcpScore(15, 10));
        check(mcpScore(0, 0) == 0, "none configured: " + mcpScore(0, 0));
        System.out.println("EffectivenessScorerTest OK");
    }

    private static int mcpScore(int configured, int used) {
        List<String> servers = IntStream.range(0, configured).mapToObj(i -> "s" + i).toList();
        List<String> calls = IntStream.range(0, used).mapToObj(i -> "mcp:s" + i + "/tool").toList();
        var request = new CopilotRequest(LocalDateTime.now(), CopilotRequest.Ide.CLI, "chat",
                0, 0, 1, null, null, null, null, null, CopilotRequest.TokenSource.NONE,
                null, null, null, null, calls);
        return new EffectivenessScorer().score(List.of(request), servers).mcpUtilization().score();
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
