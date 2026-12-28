package io.copilotlens.analyzer;

import io.copilotlens.config.CopilotLensConfig;
import io.copilotlens.parser.CopilotRequest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Provider-API cost estimation for the parsed Copilot traffic.
 *
 * <p>GitHub Copilot itself does NOT bill on tokens (it bills on premium
 * requests). The numbers this class produces reflect what you would have
 * paid if you had called the underlying provider API directly with the
 * same token volume. Useful as an upper bound for "what does my Copilot
 * usage cost at raw API rates?".
 *
 * <p>Pricing defaults are hardcoded for common models (USD per 1M tokens:
 * input, output, cached input). Long-context surcharges are ignored.
 * Overrides via config:
 * <pre>
 *   cost.input.gpt-4o=2.50
 *   cost.output.gpt-4o=10.00
 *   cost.cached.gpt-4o=1.25    # optional, default 10% of input
 * </pre>
 */
public class CostEstimator {

    /**
     * USD per 1M tokens: {input, output, cached input}. Source: vendor pricing
     * pages as of 2026-12-28 (OpenAI, Anthropic); older rows as of 2026-09-10.
     */
    private static final Map<String, double[]> DEFAULT_PRICES;
    static {
        Map<String, double[]> m = new LinkedHashMap<>();
        // Zhipu AI
        m.put("glm-4.7-flash",     price(0.00, 0.00, 0.00)); // free tier
        // Amazon
        m.put("nova-micro",        price(0.035, 0.14));
        // Alibaba
        m.put("qwen-3.7-flash",    price(0.03, 0.13));
        // OpenAI
        m.put("gpt-4o",            price(2.50, 10.00, 1.25));
        m.put("gpt-4o-mini",       price(0.15, 0.60, 0.075));
        m.put("gpt-4.1",           price(2.00, 8.00, 0.50));
        m.put("gpt-5-nano",        price(0.05, 0.40));
        m.put("gpt-5-mini",        price(0.25, 2.00));
        m.put("gpt-5",             price(1.25, 10.00));
        m.put("gpt-5.4",           price(2.50, 15.00, 0.25));
        m.put("gpt-5.4-mini",      price(0.75, 4.50, 0.075));
        m.put("gpt-5.5",           price(5.00, 30.00, 0.50));
        m.put("gpt-5.6-sol",       price(5.00, 30.00, 0.50));
        m.put("gpt-5.6-terra",     price(2.00, 12.00, 0.20));
        m.put("gpt-5.6-luna",      price(0.20, 1.20, 0.02));
        m.put("gpt-6-astra",       price(10.00, 50.00, 1.00));
        m.put("gpt-6-sol",         price(2.00, 10.00, 0.20));
        m.put("gpt-6-luna",        price(0.10, 0.50, 0.01));
        m.put("gpt-6.1-sol",       price(2.00, 10.00, 0.10));
        m.put("gpt-6.1-terra",     price(1.00, 5.00, 0.05));
        m.put("gpt-6.2-sol",       price(2.00, 10.00, 0.10));
        m.put("gpt-6.2-astra",     price(8.00, 40.00, 0.40));
        m.put("gpt-6.3-astra",     price(8.00, 40.00, 0.40));
        // Google
        m.put("gemini-2.5-flash-lite", price(0.10, 0.40));
        m.put("gemini-3.6-flash",      price(1.50, 7.50));
        // Meta
        m.put("llama-4-scout",     price(0.17, 0.66));
        m.put("llama-4-maverick",  price(0.24, 0.97));
        // Anthropic
        m.put("claude-haiku-4.5",  price(1.00, 5.00));
        m.put("claude-haiku-5.5",  price(0.10, 0.50, 0.01));
        m.put("claude-sonnet-5",   price(2.00, 10.00, 0.20));
        m.put("claude-sonnet-5.5", price(2.00, 10.00, 0.10));
        m.put("claude-sonnet-5.6", price(2.00, 10.00, 0.10));
        m.put("claude-opus-5",     price(5.00, 25.00));
        // xAI
        m.put("grok-4.5",          price(2.00, 6.00));
        DEFAULT_PRICES = m;
    }

    private static double[] price(double in, double out) {
        return price(in, out, in / 10);
    }

    private static double[] price(double in, double out, double cached) {
        return new double[] { in, out, cached };
    }

    /** Per-request cost record. */
    public record Cost(LocalDate date, String model, int inputTokens, int outputTokens,
                       double inputCost, double outputCost) {
        public double totalCost() { return inputCost + outputCost; }
    }

    /** Aggregated cost row for one period bucket. */
    public record CostBreakdown(String label, double inputCost, double outputCost) {
        public double totalCost() { return inputCost + outputCost; }
    }

    private final CopilotLensConfig config;

    public CostEstimator() { this(CopilotLensConfig.load()); }

    public CostEstimator(CopilotLensConfig config) { this.config = config; }

    /**
     * Estimate per-request cost. Requests with no model, price or token data
     * contribute 0; see {@link #unpriced}.
     */
    public List<Cost> estimate(List<CopilotRequest> requests) {
        List<Cost> out = new ArrayList<>(requests.size());
        for (CopilotRequest r : requests) {
            String model = r.model();
            if (model == null || model.isBlank()) continue;
            double[] price = priceFor(model);
            if (price == null) price = new double[3];
            // Cached input is part of inputTokens.
            long cached = r.aggregate() == null ? 0 : r.aggregate().cacheReadTokens();
            double in = ((r.inputTokens() - cached) * price[0] + cached * price[2]) / 1_000_000.0;
            double outCost = (r.outputTokens() / 1_000_000.0) * price[1];
            out.add(new Cost(r.timestamp().toLocalDate(), model,
                    r.inputTokens(), r.outputTokens(), in, outCost));
        }
        return out;
    }

    /** Aggregate by day. */
    public List<CostBreakdown> aggregateDaily(List<Cost> costs) {
        return aggregate(costs, TrendAggregator.Period.DAILY);
    }

    /** Aggregate by ISO week. */
    public List<CostBreakdown> aggregateWeekly(List<Cost> costs) {
        return aggregate(costs, TrendAggregator.Period.WEEKLY);
    }

    /** Aggregate by calendar month. */
    public List<CostBreakdown> aggregateMonthly(List<Cost> costs) {
        return aggregate(costs, TrendAggregator.Period.MONTHLY);
    }

    /**
     * Sum input/output cost into period buckets. Bucket key comes from
     * {@link TrendAggregator#bucketKey}; each {@link Cost} carries its
     * own date so the aggregation is order-independent.
     */
    private List<CostBreakdown> aggregate(List<Cost> costs,
                                          TrendAggregator.Period period) {
        TreeMap<String, double[]> buckets = new TreeMap<>();
        for (Cost c : costs) {
            String key = TrendAggregator.bucketKey(c.date(), period);
            double[] agg = buckets.computeIfAbsent(key, k -> new double[2]);
            agg[0] += c.inputCost();
            agg[1] += c.outputCost();
        }
        List<CostBreakdown> rows = new ArrayList<>(buckets.size());
        for (var e : buckets.entrySet()) {
            rows.add(new CostBreakdown(e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        return rows;
    }

    /** Models that used tokens but have no price, with their token totals. */
    public Map<String, Long> unpriced(List<CopilotRequest> requests) {
        Map<String, Long> out = new TreeMap<>();
        for (CopilotRequest r : requests) {
            long tokens = (long) r.inputTokens() + r.outputTokens();
            if (tokens == 0) continue;
            String model = r.model() == null || r.model().isBlank() ? "unknown" : r.model();
            if (priceFor(model) == null) out.merge(model, tokens, Long::sum);
        }
        return out;
    }

    /**
     * {input, output, cached} per 1M tokens, or null when unknown. Config
     * {@code cost.input.<model>} / {@code cost.output.<model>} win; otherwise
     * the longest table key in the name.
     */
    private double[] priceFor(String model) {
        String lower = model.toLowerCase(Locale.ROOT);
        // 1) explicit config override
        String inOverride = config.get("cost.input." + lower);
        String outOverride = config.get("cost.output." + lower);
        if (inOverride != null && !inOverride.isBlank()
                && outOverride != null && !outOverride.isBlank()) {
            try {
                double in = Double.parseDouble(inOverride);
                double out = Double.parseDouble(outOverride);
                String cached = config.get("cost.cached." + lower);
                return cached == null || cached.isBlank()
                        ? price(in, out) : price(in, out, Double.parseDouble(cached));
            } catch (NumberFormatException ignored) {
                // fall through to defaults
            }
        }
        // 2) longest table key; "gpt-5" must not price "gpt-5.7-x"
        String best = null;
        for (String key : DEFAULT_PRICES.keySet()) {
            int at = lower.indexOf(key);
            if (at < 0) continue;
            int end = at + key.length();
            if (end < lower.length() && (lower.charAt(end) == '.'
                    || Character.isDigit(lower.charAt(end)))) continue;
            if (best == null || key.length() > best.length()) best = key;
        }
        return best == null ? null : DEFAULT_PRICES.get(best);
    }
}
