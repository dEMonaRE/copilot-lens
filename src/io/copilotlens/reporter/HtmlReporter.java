package io.copilotlens.reporter;

import io.copilotlens.analyzer.CostEstimator;
import io.copilotlens.analyzer.EffectivenessScorer.CategoryScore;
import io.copilotlens.analyzer.EffectivenessScorer.Score;
import io.copilotlens.analyzer.StatsAggregator.Report;
import io.copilotlens.parser.CopilotRequest;
import io.copilotlens.reporter.DashboardReporter.Summary;
import io.copilotlens.reporter.DashboardReporter.Usage;
import io.copilotlens.reporter.SvgChart.Series;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/** Self-contained HTML report: inline CSS and SVG, no external resources. */
public class HtmlReporter {

    private static final String[] COLORS = {
        "#4c8dff", "#f2a33c", "#3fb950", "#d16df0", "#f0626d", "#2fc4c4", "#c9b400", "#ff7ac0", "#8a6d5a"
    };
    /** Models coloured for their token share; the rest of the palette goes to request-heavy ones. */
    private static final int TOKEN_MODEL_COLORS = 6;
    private static final String OTHER_COLOR = "#8b949e";
    private static final int MAX_DAILY_BARS = 120;

    private static final String STYLE = """
            :root { --bg:#f6f8fa; --card:#fff; --text:#1f2328; --muted:#59636e; --border:#d1d9e0; --accent:#0969da; }
            @media (prefers-color-scheme: dark) {
              :root { --bg:#0d1117; --card:#161b22; --text:#e6edf3; --muted:#9198a1; --border:#30363d; --accent:#58a6ff; }
            }
            * { box-sizing:border-box; }
            body { font-family:'Segoe UI',system-ui,sans-serif; max-width:1100px; margin:0 auto; padding:24px 20px 40px;
                   background:var(--bg); color:var(--text); }
            h1 { margin:0 0 4px; }
            h2 { font-size:18px; margin:32px 0 10px; }
            h3 { font-size:14px; margin:0 0 10px; color:var(--muted); }
            .meta, .note, .empty { color:var(--muted); font-size:13px; }
            nav a { color:var(--accent); margin-right:14px; font-size:14px; text-decoration:none; }
            .panel { background:var(--card); border:1px solid var(--border); border-radius:10px; padding:16px; margin-bottom:12px; overflow-x:auto; }
            .cards { display:grid; grid-template-columns:repeat(auto-fit,minmax(230px,1fr)); gap:12px; margin-top:18px; }
            .card { background:var(--card); border:1px solid var(--border); border-radius:10px; padding:14px 16px; }
            .card span { display:block; color:var(--muted); font-size:12px; text-transform:uppercase; }
            .card b { display:block; font-size:28px; color:var(--accent); margin:4px 0; }
            .card small { color:var(--muted); }
            table { width:100%; border-collapse:collapse; font-size:14px; }
            th { text-align:right; color:var(--muted); font-size:12px; text-transform:uppercase; padding:8px; }
            td { text-align:right; padding:8px; border-top:1px solid var(--border); white-space:nowrap; }
            th:first-child, td:first-child, th.left, td.left { text-align:left; }
            td.title { white-space:normal; overflow-wrap:anywhere; }
            i { display:inline-block; width:11px; height:11px; border-radius:3px; margin-right:7px; }
            svg { width:100%; height:auto; display:block; }
            .axis { fill:var(--muted); font-size:11px; }
            .grid { stroke:var(--border); stroke-width:1; }
            .legend { list-style:none; display:flex; flex-wrap:wrap; gap:6px 18px; padding:0; margin:0 0 12px; font-size:13px; }
            .two { display:grid; grid-template-columns:repeat(auto-fit,minmax(440px,1fr)); gap:12px; }
            .two .panel { margin:0; }
            .donut-row { display:flex; align-items:center; gap:18px; }
            svg.donut { width:170px; flex:none; }
            .donut-value { fill:var(--text); font-size:22px; font-weight:700; }
            .donut-legend { font-size:13px; }
            .donut-legend td { padding:4px 6px; }
            .meter { background:var(--border); border-radius:4px; height:8px; width:160px; }
            .meter div { background:var(--accent); border-radius:4px; height:8px; }
            """;

    /** Name to colour, so a model or source looks the same in every chart. */
    private final Map<String, String> colors = new LinkedHashMap<>();

    public void write(Report report, Score score, int days, Path output) throws IOException {
        Files.writeString(output, render(report, score, days, LocalDate.now()));
    }

    String render(Report report, Score score, int days, LocalDate today) {
        List<CopilotRequest> requests = report.allRequests();
        Summary s = DashboardReporter.summarize(requests, today, days);
        CostEstimator estimator = new CostEstimator();
        List<CostEstimator.Cost> costs = estimator.estimate(requests);

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n<html lang='en'>\n<head>\n<meta charset='utf-8'>\n")
          .append("<meta name='viewport' content='width=device-width, initial-scale=1'>\n")
          .append("<title>Copilot Lens Report</title>\n<style>\n").append(STYLE)
          .append("</style>\n</head>\n<body>\n<h1>GitHub Copilot Lens Report</h1>\n");
        sb.append("<p class='meta'>").append(s.firstDay()).append(" to ").append(s.lastDay())
          .append(" · active on ").append(s.activeDays()).append(" of ")
          .append(ChronoUnit.DAYS.between(s.firstDay(), s.lastDay()) + 1).append(" days · generated ")
          .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
          .append("</p>\n");
        if (s.all().requests == 0) {
            return sb.append("<p>No Copilot activity found.</p>\n</body>\n</html>\n").toString();
        }
        sb.append("<nav><a href='#trend'>Daily trend</a><a href='#models'>Models</a>")
          .append("<a href='#recent'>Recent days</a><a href='#score'>Score</a><a href='#cost'>Cost</a>")
          .append("<a href='#hours'>Hours</a><a href='#top'>Top requests</a></nav>\n");

        assignColors(s);
        cards(sb, s, score, costs);
        trend(sb, requests, s);
        models(sb, s, costs);
        recent(sb, s);
        score(sb, score);
        cost(sb, costs, estimator.unpriced(requests));
        hours(sb, requests);
        top(sb, report.largestRequests());

        sb.append("<p class='note'>Token source: ")
          .append(number(report.reportedRequestCount())).append(" reported by the logs, ")
          .append(number(report.estimatedRequestCount())).append(" BPE-estimated, ")
          .append(number(report.estimatedHeuristicRequestCount())).append(" heuristic, ")
          .append(number(report.noneTokenRequestCount())).append(" without token data.");
        if (report.latencySampleCount() > 0) {
            sb.append(" Average latency ").append(number(Math.round(report.avgLatencyMs()))).append(" ms over ")
              .append(number(report.latencySampleCount())).append(" requests.");
        }
        return sb.append("</p>\n</body>\n</html>\n").toString();
    }

    private void assignColors(Summary s) {
        colors.clear();
        int next = 0;
        for (String source : byValue(s.sources(), u -> u.total())) colors.put(source, COLORS[next++ % COLORS.length]);
        next = 0;
        for (String model : byValue(s.models(), u -> u.total())) {
            if (next < TOKEN_MODEL_COLORS) colors.put(model, COLORS[next++]);
        }
        for (String model : byValue(s.models(), u -> u.requests)) {
            if (next < COLORS.length && !colors.containsKey(model)) colors.put(model, COLORS[next++]);
        }
    }

    private static List<String> byValue(Map<String, Usage> usage, Function<Usage, Long> value) {
        return usage.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, Usage> e) -> value.apply(e.getValue()))
                        .reversed())
                .map(Map.Entry::getKey)
                .toList();
    }

    private void cards(StringBuilder sb, Summary s, Score score, List<CostEstimator.Cost> costs) {
        Usage all = s.all();
        sb.append("<div class='cards'>");
        card(sb, "Requests", number(all.requests), number(all.requests / s.activeDays()) + " per active day");
        card(sb, "Total tokens", compact(all.total()),
                "input " + compact(all.input) + " · output " + compact(all.output));
        card(sb, "Daily average", compact(all.total() / s.activeDays()), "tokens per active day");
        card(sb, "Last " + s.recentDays().size() + " days", compact(s.recent().total()),
                number(s.recent().requests) + " requests");
        card(sb, "Premium requests", number(Math.round(s.premiumRequests())), "reported by Copilot CLI");
        card(sb, "Est. API cost", money(costs.stream().mapToDouble(CostEstimator.Cost::totalCost).sum()),
                "list prices, not your bill");
        if (score != null) {
            card(sb, "Effectiveness", score.total() + " / " + score.maxTotal(), "see breakdown below");
        }
        sb.append("</div>\n");
    }

    private void card(StringBuilder sb, String label, String value, String note) {
        sb.append("<div class='card'><span>").append(label).append("</span><b>").append(value)
          .append("</b><small>").append(note).append("</small></div>");
    }

    /** Stacked daily (or weekly, for long histories) tokens and requests. */
    private void trend(StringBuilder sb, List<CopilotRequest> requests, Summary s) {
        boolean weekly = ChronoUnit.DAYS.between(s.firstDay(), s.lastDay()) >= MAX_DAILY_BARS;
        List<String> labels = new ArrayList<>();
        Map<LocalDate, Integer> index = new LinkedHashMap<>();
        DateTimeFormatter label = DateTimeFormatter.ofPattern("MM-dd");
        for (LocalDate d = s.firstDay(); !d.isAfter(s.lastDay()); d = d.plusDays(1)) {
            LocalDate bucket = weekly ? d.minusDays(d.getDayOfWeek().getValue() - 1L) : d;
            Integer at = index.get(bucket);
            if (at == null) {
                at = labels.size();
                index.put(bucket, at);
                labels.add(bucket.format(label));
            }
            index.put(d, at);
        }
        Function<CopilotRequest, Integer> bucket = r -> index.get(r.timestamp().toLocalDate());
        Function<CopilotRequest, Long> tokens = r -> (long) r.inputTokens() + r.outputTokens();
        String period = weekly ? "Weekly" : "Daily";

        sb.append("<h2 id='trend'>").append(period).append(" trend</h2>\n");
        chart(sb, period + " tokens by model", labels,
                stack(requests, labels.size(), bucket, HtmlReporter::model, tokens), "tokens");
        chart(sb, period + " tokens by source", labels,
                stack(requests, labels.size(), bucket, DashboardReporter::source, tokens), "tokens");
        chart(sb, period + " requests by source", labels,
                stack(requests, labels.size(), bucket, DashboardReporter::source,
                        r -> (long) r.requestCount()), "requests");
        sb.append("<p class='note'>Hover a bar for the exact value. Copilot CLI totals appear on the day ")
          .append("their session closes. VS Code chat logs often omit tokens.</p>\n");
    }

    private void chart(StringBuilder sb, String title, List<String> labels, List<Series> series, String unit) {
        sb.append("<div class='panel'><h3>").append(title).append("</h3>")
          .append(SvgChart.legend(series))
          .append(SvgChart.stackedBars(labels, series, unit, 260))
          .append("</div>\n");
    }

    /** Sums {@code value} per key and bucket, ranked and coloured. */
    private List<Series> stack(List<CopilotRequest> requests, int buckets,
                               Function<CopilotRequest, Integer> bucket,
                               Function<CopilotRequest, String> key,
                               Function<CopilotRequest, Long> value) {
        Map<String, long[]> byKey = new LinkedHashMap<>();
        for (CopilotRequest r : requests) {
            byKey.computeIfAbsent(key.apply(r), k -> new long[buckets])[bucket.apply(r)] += value.apply(r);
        }
        List<Series> all = new ArrayList<>();
        byKey.forEach((name, values) -> all.add(new Series(name, OTHER_COLOR, values)));
        return ranked(all, buckets);
    }

    /** Largest first; series without a colour of their own are folded into "other". */
    private List<Series> ranked(List<Series> series, int buckets) {
        List<Series> sorted = new ArrayList<>(series);
        sorted.removeIf(x -> x.total() == 0);
        sorted.sort(Comparator.comparingLong(Series::total).reversed());
        List<Series> out = new ArrayList<>();
        long[] other = new long[buckets];
        int others = 0;
        for (Series x : sorted) {
            String color = colors.get(x.name());
            if (color != null) {
                out.add(new Series(x.name(), color, x.values()));
            } else {
                for (int i = 0; i < buckets; i++) other[i] += x.values()[i];
                others++;
            }
        }
        if (others > 0) out.add(new Series("other (" + others + ")", OTHER_COLOR, other));
        return out;
    }

    private void models(StringBuilder sb, Summary s, List<CostEstimator.Cost> costs) {
        Map<String, Double> costByModel = new LinkedHashMap<>();
        for (CostEstimator.Cost c : costs) costByModel.merge(c.model(), c.totalCost(), Double::sum);

        sb.append("<h2 id='models'>Models and sources</h2>\n<div class='two'>");
        donut(sb, "Tokens by model", s.models(), u -> u.total(), "tokens");
        donut(sb, "Tokens by source", s.sources(), u -> u.total(), "tokens");
        donut(sb, "Requests by model", s.models(), u -> u.requests, "requests");
        donut(sb, "Requests by source", s.sources(), u -> u.requests, "requests");
        sb.append("</div>\n<div class='panel' style='margin-top:12px'><table><tr><th>Model</th><th>Requests</th>")
          .append("<th>Input</th><th>Output</th><th>Total</th><th>Share</th><th>Last ")
          .append(s.recentDays().size()).append("d</th><th>Est. cost</th></tr>");
        s.models().entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, Usage> e) -> e.getValue().total())
                        .thenComparingLong(e -> e.getValue().requests).reversed())
                .forEach(e -> {
                    Usage u = e.getValue();
                    Usage recent = s.recentModels().get(e.getKey());
                    double cost = costByModel.getOrDefault(e.getKey(), 0.0);
                    sb.append("<tr><td>").append(escape(e.getKey()))
                      .append("</td><td>").append(number(u.requests))
                      .append("</td><td>").append(dash(u.input))
                      .append("</td><td>").append(dash(u.output))
                      .append("</td><td>").append(dash(u.total()))
                      .append("</td><td>").append(u.total() == 0 ? "-" : String.format(Locale.ROOT,
                              "%.1f%%", 100.0 * u.total() / s.all().total()))
                      .append("</td><td>").append(dash(recent == null ? 0 : recent.total()))
                      .append("</td><td>").append(cost == 0 ? "-" : money(cost))
                      .append("</td></tr>");
                });
        sb.append("</table></div>\n");
    }

    private void donut(StringBuilder sb, String title, Map<String, Usage> usage,
                       Function<Usage, Long> value, String unit) {
        List<Series> series = new ArrayList<>();
        usage.forEach((name, u) -> series.add(new Series(name, OTHER_COLOR, new long[] {value.apply(u)})));
        sb.append("<div class='panel'><h3>").append(title).append("</h3>")
          .append(SvgChart.donut(ranked(series, 1), unit, DashboardReporter::compact))
          .append("</div>");
    }

    private void recent(StringBuilder sb, Summary s) {
        sb.append("<h2 id='recent'>Last ").append(s.recentDays().size()).append(" days</h2>\n")
          .append("<div class='panel'><table><tr><th>Day</th><th>Requests</th><th>Input</th>")
          .append("<th>Output</th><th>Total</th></tr>");
        DateTimeFormatter day = DateTimeFormatter.ofPattern("yyyy-MM-dd EEE", Locale.ENGLISH);
        s.recentDays().forEach((date, u) -> usageRow(sb, date.format(day), u));
        usageRow(sb, "Total", s.recent());
        sb.append("</table></div>\n");
    }

    private void usageRow(StringBuilder sb, String label, Usage u) {
        sb.append("<tr><td>").append(label).append("</td><td>").append(number(u.requests))
          .append("</td><td>").append(dash(u.input)).append("</td><td>").append(dash(u.output))
          .append("</td><td>").append(dash(u.total())).append("</td></tr>");
    }

    private void score(StringBuilder sb, Score score) {
        if (score == null) return;
        sb.append("<h2 id='score'>Effectiveness score: ").append(score.total()).append(" / ")
          .append(score.maxTotal()).append("</h2>\n<div class='panel'><table><tr><th>Category</th>")
          .append("<th>Score</th><th class='left'></th><th class='left'>Based on</th></tr>");
        for (CategoryScore c : List.of(score.promptQuality(), score.toolUtilization(),
                score.efficiency(), score.mcpUtilization(), score.engagement())) {
            sb.append("<tr><td>").append(escape(c.label())).append("</td><td>")
              .append(c.score()).append(" / ").append(c.maxScore())
              .append("</td><td class='left'><div class='meter'><div style='width:")
              .append(100 * c.score() / Math.max(1, c.maxScore()))
              .append("%'></div></div></td><td class='left title'>").append(escape(c.detail()))
              .append("</td></tr>");
        }
        sb.append("</table>");
        if (score.total() < score.maxTotal() && !score.tips().isEmpty()) {
            sb.append("<ul>");
            score.tips().forEach(t -> sb.append("<li>").append(escape(t)).append("</li>"));
            sb.append("</ul>");
        }
        sb.append("</div>\n");
    }

    private void cost(StringBuilder sb, List<CostEstimator.Cost> costs, Map<String, Long> unpriced) {
        Map<YearMonth, double[]> months = new TreeMap<>();
        for (CostEstimator.Cost c : costs) {
            double[] m = months.computeIfAbsent(YearMonth.from(c.date()), k -> new double[2]);
            m[0] += c.inputCost();
            m[1] += c.outputCost();
        }
        sb.append("<h2 id='cost'>Estimated API cost</h2>\n<div class='panel'><table><tr><th>Month</th>")
          .append("<th>Input</th><th>Output</th><th>Total</th></tr>");
        months.forEach((month, m) -> sb.append("<tr><td>").append(month).append("</td><td>")
                .append(money(m[0])).append("</td><td>").append(money(m[1])).append("</td><td>")
                .append(money(m[0] + m[1])).append("</td></tr>"));
        sb.append("</table><p class='note'>What these tokens would cost at vendor list prices. ")
          .append("Copilot bills premium requests, not tokens.");
        if (!unpriced.isEmpty()) {
            sb.append(" Counted as $0 (no price, or a local model): ")
              .append(escape(String.join(", ", unpriced.keySet()))).append(".");
        }
        sb.append("</p></div>\n");
    }

    /** Copilot CLI rows summarise whole sessions, so they carry no usable hour. */
    private void hours(StringBuilder sb, List<CopilotRequest> requests) {
        List<CopilotRequest> timed = requests.stream().filter(r -> r.aggregate() == null).toList();
        List<String> labels = new ArrayList<>();
        for (int h = 0; h < 24; h++) labels.add(String.format(Locale.ROOT, "%02d", h));
        sb.append("<h2 id='hours'>Hour of day</h2>\n");
        chart(sb, "Requests by local hour (without Copilot CLI session totals)", labels,
                stack(timed, 24, r -> r.timestamp().getHour(), DashboardReporter::source, r -> 1L),
                "requests");
    }

    private void top(StringBuilder sb, List<CopilotRequest> requests) {
        sb.append("<h2 id='top'>Largest requests</h2>\n<div class='panel'><table><tr><th>Time</th>")
          .append("<th class='left'>Source</th><th class='left'>Model</th><th>Input</th><th>Output</th>")
          .append("<th class='left'>Prompt</th></tr>");
        DateTimeFormatter time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
        for (CopilotRequest r : requests) {
            sb.append("<tr><td>").append(r.timestamp().format(time))
              .append("</td><td class='left'>").append(escape(DashboardReporter.source(r)))
              .append("</td><td class='left'>").append(escape(model(r)))
              .append("</td><td>").append(dash(r.inputTokens()))
              .append("</td><td>").append(dash(r.outputTokens()))
              .append("</td><td class='left title'>").append(escape(r.summary()))
              .append("</td></tr>");
        }
        sb.append("</table></div>\n");
    }

    private static String model(CopilotRequest r) {
        return r.model() == null || r.model().isEmpty() ? "unknown" : r.model();
    }

    private static String compact(long n) {
        return DashboardReporter.compact(n);
    }

    private static String dash(long tokens) {
        return tokens == 0 ? "-" : compact(tokens);
    }

    private static String number(long n) {
        return String.format(Locale.ROOT, "%,d", n);
    }

    private static String money(double usd) {
        return String.format(Locale.ROOT, "$%,.2f", usd);
    }

    static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
