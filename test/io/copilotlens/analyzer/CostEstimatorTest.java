package io.copilotlens.analyzer;

import io.copilotlens.parser.CopilotRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

public class CostEstimatorTest {

    public static void main(String[] args) {
        CostEstimator estimator = new CostEstimator();
        List<CopilotRequest> requests = List.of(
                million("gpt-5.6-luna"), million("claude-sonnet-5.5"),
                million("gpt-4o-mini-2024-07-18"), million("gpt-5.9-new"));

        List<CostEstimator.Cost> costs = estimator.estimate(requests);
        check(costs.get(0).inputCost(), 0.20);
        check(costs.get(1).inputCost(), 2.00);
        check(costs.get(2).inputCost(), 0.15);
        // A newer version must not inherit the price of "gpt-5".
        check(costs.get(3).inputCost(), 0);
        if (!estimator.unpriced(requests).keySet().equals(Set.of("gpt-5.9-new"))) {
            throw new AssertionError("unpriced " + estimator.unpriced(requests));
        }
        System.out.println("CostEstimatorTest OK");
    }

    private static CopilotRequest million(String model) {
        return new CopilotRequest(LocalDateTime.of(2026, 1, 1, 0, 0), CopilotRequest.Ide.VSCODE,
                "x", 1_000_000, 0, 1, "s", null, model, "p", null,
                CopilotRequest.TokenSource.REPORTED, null, null, null, null, null);
    }

    private static void check(double actual, double expected) {
        if (Math.abs(actual - expected) > 1e-9) {
            throw new AssertionError("expected " + expected + " got " + actual);
        }
    }
}
