package io.copilotlens.reporter;

import io.copilotlens.analyzer.EffectivenessScorer;
import io.copilotlens.analyzer.EffectivenessScorer.CategoryScore;
import io.copilotlens.analyzer.EffectivenessScorer.Score;
import io.copilotlens.analyzer.StatsAggregator.Report;
import io.copilotlens.analyzer.TrendAggregator.Period;
import io.copilotlens.analyzer.TrendAggregator.TrendPoint;
import io.copilotlens.parser.CopilotRequest;
import io.copilotlens.snapshot.Snapshot;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * RTK-style terminal output. ANSI renkli kutu cizimi, bar grafikleri.
 * RTK'nin `gain` ciktisina benzer format.
 */
public class CliReporter {

    // ANSI escape sequences — Unicode escape avoids source-encoding issues
    private static final String ESC = "";
    private static final String RESET = ESC + "[0m";
    private static final String BOLD = ESC + "[1m";
    private static final String DIM = ESC + "[2m";
    private static final String CYAN = ESC + "[36m";
    private static final String GREEN = ESC + "[32m";
    private static final String YELLOW = ESC + "[33m";
    private static final String RED = ESC + "[31m";
    private static final String BLUE = ESC + "[34m";
    private static final String GRAY = ESC + "[90m";
    private static final String MAGENTA = ESC + "[35m";

    private final boolean ansi;

    public CliReporter(boolean ansi) {
        this.ansi = ansi;
    }

    /** The live view of {@code watch}. */
    public void print(Report report) {
        printBanner();
        printModelDistribution(report);
        printDetails(report);
    }

    /** The sections {@code --full} adds below the summary. */
    public void printDetails(Report report) {
        printStats(report);
        printCliUsage(report);
        if (!report.dailyDistribution().isEmpty()) {
            printDailyHistory(report.dailyDistribution());
        }
        printContextSnapshot(report);
        printProviderDistribution(report);
        printTopRequests(report.largestRequests());
        printHourlyDistribution(report.hourlyDistribution());
        printFooter(report);
    }

    public void printHistory(Report report) {
        printBanner();
        section("Daily request history");
        if (report.dailyDistribution().isEmpty()) {
            c(GRAY, "  No data yet.");
            System.out.println();
            return;
        }
        int max = report.dailyDistribution().values().stream().max(Integer::compare).orElse(1);
        for (Map.Entry<LocalDate, Integer> e : report.dailyDistribution().entrySet()) {
            System.out.printf(Locale.ROOT, "  %s  %,7d  ", e.getKey(), e.getValue());
            System.out.println(bar(e.getValue(), max, 40));
        }
    }

    private void c(String color, String text) {
        if (ansi) System.out.print(color + text + RESET);
        else System.out.print(text);
    }

    private void printBanner() {
        new DashboardReporter(ansi).header();
    }

    private void section(String title) {
        System.out.println();
        System.out.print("  ");
        c(BOLD, title.toUpperCase(Locale.ROOT));
        System.out.println();
        c(GRAY, "  " + repeat('─', 72));
        System.out.println();
    }

    private void printStats(Report r) {
        section("Per request");
        System.out.println("  Average input     " + tokens(r.avgInputTokens(), " tokens"));
        System.out.println("  Average output    " + tokens(r.avgOutputTokens(), " tokens"));
        System.out.println("  Largest input     " + tokens(r.maxInputTokens(), " tokens"));
        System.out.println("  Largest output    " + tokens(r.maxOutputTokens(), " tokens"));
        if (r.latencySampleCount() > 0) {
            System.out.printf(Locale.ROOT, "  Average latency   %,.0f ms (%,d samples)%n",
                    r.avgLatencyMs(), r.latencySampleCount());
        }
        // Gap-capped active duration so paused sessions aren't counted as hours of activity.
        long durationMs = r.activeDurationMs();
        if (durationMs > 0) {
            long singles = r.allRequests().stream().filter(q -> q.aggregate() == null).count();
            System.out.printf(Locale.ROOT, "  Tempo             %.1f requests per active hour%n",
                    singles / (durationMs / 3_600_000.0));
        }
    }

    private static String tokens(double value, String unit) {
        return value > 0 ? String.format(Locale.ROOT, "%,.0f%s", value, unit) : "unknown";
    }

    /** Per-model totals for the records that carry Copilot's own counters. */
    private void printCliUsage(Report r) {
        Map<String, long[]> byModel = new java.util.TreeMap<>();
        Map<String, Double> premium = new java.util.HashMap<>();
        long unknownInput = 0;
        for (CopilotRequest q : r.allRequests()) {
            CopilotRequest.Aggregate a = q.aggregate();
            if (a == null) continue;
            long[] t = byModel.computeIfAbsent(String.valueOf(q.model()), k -> new long[4]);
            t[0] += a.requests();
            t[1] += q.inputTokens();
            t[2] += a.cacheReadTokens();
            t[3] += q.outputTokens();
            premium.merge(String.valueOf(q.model()), a.premiumRequests(), Double::sum);
            if (q.inputTokens() == 0) unknownInput += a.requests();
        }
        if (byModel.isEmpty()) return;

        section("Copilot CLI (reported by Copilot)");
        System.out.printf(Locale.ROOT, "  %-22s %9s %9s %9s %9s %8s%n",
                "model", "requests", "input", "cached", "output", "premium");
        byModel.forEach((model, t) -> System.out.printf(Locale.ROOT,
                "  %-22s %,9d %9s %9s %9s %8.0f%n",
                truncate(model, 21), t[0], DashboardReporter.compact(t[1]),
                DashboardReporter.compact(t[2]), DashboardReporter.compact(t[3]), premium.get(model)));
        if (unknownInput > 0) {
            c(GRAY, String.format(Locale.ROOT,
                    "  %,d requests have no input/premium data yet (session not closed).", unknownInput));
            System.out.println();
        }
    }

    private void printDailyHistory(Map<LocalDate, Integer> daily) {
        if (daily.size() < 2) return;
        section("Daily requests (" + daily.size() + " active days)");
        int max = daily.values().stream().max(Integer::compare).orElse(1);
        daily.forEach((d, count) -> System.out.println(
                String.format(Locale.ROOT, "  %s  %,7d  ", d, count) + bar(count, max, 40)));
    }

    /** Build a green bar scaled to value/max over {@code width} chars. */
    private String bar(int value, int max, int width) {
        return colorStr(GREEN, DashboardReporter.bar(value, max, width));
    }

    private void printTopRequests(List<CopilotRequest> largest) {
        if (largest.isEmpty()) return;
        section("Top 10 largest requests");

        int maxTokens = Math.max(1, largest.get(0).inputTokens());
        for (int i = 0; i < largest.size(); i++) {
            CopilotRequest r = largest.get(i);
            System.out.println(String.format(Locale.ROOT, "  %2d. %s %s%s  %7s  ",
                    i + 1, r.timestamp().toLocalDate(), formatTime(r.timestamp()), ideBadge(r.ide()),
                    DashboardReporter.compact(r.inputTokens()))
                    + bar(r.inputTokens(), maxTokens, 25));

            if (r.summary() != null && !r.summary().isEmpty()) {
                c(GRAY, "      " + truncate(r.summary().replaceAll("\\s+", " "), 66));
                System.out.println();
            }
        }
    }

    private void printModelDistribution(Report r) {
        if (r.modelDistribution().isEmpty()) return;
        section("Requests by model");
        printShares(r.modelDistribution());
    }

    private void printProviderDistribution(Report r) {
        if (r.providerDistribution().isEmpty()) return;
        section("Requests by provider");
        printShares(r.providerDistribution());
    }

    private void printShares(Map<String, Integer> counts) {
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        int max = counts.values().stream().max(Integer::compare).orElse(1);
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> System.out.println(String.format(Locale.ROOT, "  %-34s %,7d %5.1f%%  ",
                        truncate(e.getKey(), 33), e.getValue(), 100.0 * e.getValue() / total)
                        + bar(e.getValue(), max, 20)));
    }

    /**
     * IntelliJ session.usage_info eventlerinden context snapshot özeti.
     * Endpoint = "backgroundAgent/sessionUpdate" olan isteklerden summary içindeki
     * "ctx=X/Y conv=Z sys=W tools=V" parse edilir.
     */
    private void printContextSnapshot(Report r) {
        java.util.regex.Pattern SUMMARY_CTX = java.util.regex.Pattern.compile(
                "ctx=(\\d+)/(\\d+)\\s*\\+(\\d+)\\s*conv=(\\d+)\\s*sys=(\\d+)\\s*tools=(\\d+)");

        List<CopilotRequest> events = new ArrayList<>();
        for (CopilotRequest req : r.allRequests()) {
            if ("backgroundAgent/sessionUpdate".equals(req.endpoint())
                    && req.summary() != null && req.summary().contains("ctx=")) {
                events.add(req);
            }
        }
        if (events.isEmpty()) return;

        section("Context Snapshots (IntelliJ session.usage_info)");

        int firstCtx = 0, firstLimit = 0, firstConv = 0, firstSys = 0, firstTools = 0;
        int lastCtx = 0, lastLimit = 0, lastConv = 0;
        int turnCount = 0;
        int totalDelta = 0;

        for (int i = 0; i < events.size(); i++) {
            java.util.regex.Matcher m = SUMMARY_CTX.matcher(events.get(i).summary());
            if (!m.find()) continue;
            int ctx = Integer.parseInt(m.group(1));
            int limit = Integer.parseInt(m.group(2));
            int delta = Integer.parseInt(m.group(3));
            int conv = Integer.parseInt(m.group(4));
            int sys = Integer.parseInt(m.group(5));
            int tools = Integer.parseInt(m.group(6));

            if (i == 0) {
                firstCtx = ctx; firstLimit = limit; firstConv = conv; firstSys = sys; firstTools = tools;
            }
            lastCtx = ctx; lastLimit = limit; lastConv = conv;
            totalDelta += delta;
            turnCount++;
        }

        System.out.printf(Locale.ROOT, "  Token limit        %,d%n", lastLimit);
        System.out.printf(Locale.ROOT, "  Context now        %,d / %,d  (%.1f%%)%n",
                lastCtx, lastLimit, 100.0 * lastCtx / lastLimit);
        System.out.printf(Locale.ROOT, "  Conversation       %,d -> %,d  (+%,d tokens)%n",
                firstConv, lastConv, lastConv - firstConv);
        System.out.printf(Locale.ROOT, "  System overhead    %,d tokens (constant)%n", firstSys);
        System.out.printf(Locale.ROOT, "  Tool definitions   %,d tokens (constant)%n", firstTools);
        System.out.printf(Locale.ROOT, "  Turns              %d  (+%,d tokens total)%n",
                turnCount, totalDelta);
    }

    private void printHourlyDistribution(Map<String, Integer> hourly) {
        if (hourly.isEmpty()) return;
        section("Requests by hour");

        int max = hourly.values().stream().max(Integer::compare).orElse(1);
        for (int h = 0; h < 24; h++) {
            int count = hourly.getOrDefault(h + ":00", 0);
            if (count == 0) continue;
            System.out.println(String.format(Locale.ROOT, "  %02d:00  %,7d  ", h, count)
                    + bar(count, max, 40));
        }
    }

    private void printFooter(Report r) {
        System.out.println();
        if (r.maxInputTokens() > 50_000) {
            c(YELLOW, "  A request used 50k+ input tokens. Close unused files to narrow the context.");
            System.out.println();
        }
        if (r.noneTokenRequestCount() > 0) {
            c(GRAY, String.format(Locale.ROOT,
                    "  %,d requests have no token data in their logs; totals exclude them.",
                    r.noneTokenRequestCount()));
            System.out.println();
        }
        int estimated = r.estimatedRequestCount() + r.estimatedHeuristicRequestCount();
        if (estimated > 0) {
            c(GRAY, String.format(Locale.ROOT, "  %,d requests have estimated token counts.", estimated));
            System.out.println();
        }
    }

    /** IDE renkli badge. VSCode mavi, IntelliJ mor, Cursor cyan, Windsurf magenta. */
    private String ideBadge(CopilotRequest.Ide ide) {
        return switch (ide) {
            case VSCODE   -> colorStr(BLUE, " VSCode");
            case INTELLIJ -> colorStr(MAGENTA, " IDEA ");
            case CURSOR   -> colorStr(CYAN, " Cursor");
            case WINDSURF -> colorStr(RED, " Wndsrf");
            case CLI      -> colorStr(GREEN, " CLI   ");
        };
    }

    /**
     * LocalDateTime.toString() saniye 0 olduğunda HH:MM (16 char) döner; biz
     * her zaman HH:MM:SS istiyoruz. DateTimeFormatter ile güvenli biçimde formatlar.
     */
    private static String formatTime(java.time.LocalDateTime ts) {
        return ts.toLocalTime().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
    }

    /** Render the ASCII trend chart for the given points. */
    public void printTrend(List<TrendPoint> points, Period period, int totalSnapshots) {
        printBanner();
        String title = switch (period) {
            case DAILY   -> "Daily Trend";
            case WEEKLY  -> "Weekly Trend";
            case MONTHLY -> "Monthly Trend";
        };
        c(BOLD, title + " (last " + points.size() + " of " + totalSnapshots + " snapshots)");
        System.out.println();
        c(GRAY, repeat('-', 64));
        System.out.println();

        if (points.isEmpty()) {
            c(GRAY, "  No snapshots in range.");
            System.out.println();
            return;
        }

        long max = Math.max(1, points.stream().mapToLong(TrendPoint::totalTokens).max().orElse(1));
        int barWidth = Math.min(40, Math.max(8, 64 - 18));
        for (TrendPoint p : points) {
            int w = (int) ((double) p.totalTokens() / max * barWidth);
            System.out.printf(Locale.ROOT, "  %-12s  ", p.label());
            color(GREEN, repeat('#', Math.max(0, w)));
            System.out.printf(Locale.ROOT, " %5d req  %,7d tok%n",
                    p.requestCount(), p.totalTokens());
        }
        System.out.println();
        c(GRAY, "  Tip: copilot-lens trend --period=weekly|monthly --days=N");
        System.out.println();
    }

    /** Confirmation line after a snapshot is persisted. */
    public void printSnapshotConfirmation(Snapshot s, Path dir) {
        printBanner();
        c(BOLD, "Snapshot saved");
        System.out.println();
        c(GRAY, repeat('-', 64));
        System.out.println();
        System.out.printf(Locale.ROOT, "  Date              %s%n", s.date());
        System.out.printf(Locale.ROOT, "  IDE               %s%n", s.ide());
        System.out.printf(Locale.ROOT, "  Requests          %,d%n", s.requestCount());
        System.out.printf(Locale.ROOT, "  Input tokens      %,d%n", s.totalInputTokens());
        System.out.printf(Locale.ROOT, "  Output tokens     %,d%n", s.totalOutputTokens());
        System.out.printf(Locale.ROOT, "  Total tokens      %,d%n", s.totalTokens());
        System.out.println();
        c(GRAY, "  File: " + dir.resolve(s.date() + ".json"));
        System.out.println();
    }

    /** P1.2: render the Effectiveness Score card with categories and tips. */
    public void printScore(Score score) {
        section("Effectiveness Score  " + score.total() + " / " + score.maxTotal());
        printCategoryRow(score.promptQuality());
        printCategoryRow(score.toolUtilization());
        printCategoryRow(score.efficiency());
        printCategoryRow(score.mcpUtilization());
        printCategoryRow(score.engagement());
        if (!score.tips().isEmpty()) {
            System.out.println();
            c(BOLD, "  Tips:");
            System.out.println();
            for (String tip : score.tips()) {
                c(GRAY, "  - ");
                c(DIM, tip);
                System.out.println();
            }
        }
    }

    private void printCategoryRow(CategoryScore c) {
        System.out.println(String.format(Locale.ROOT, "  %-18s %2d/%d  ", c.label(), c.score(), c.maxScore())
                + colorStr(GREEN, String.format("%-10s",
                        DashboardReporter.bar(c.score(), c.maxScore(), 10)))
                + "  " + c.detail());
    }

    private void color(String color, String text) {
        if (ansi) System.out.print(color + text + RESET);
        else System.out.print(text);
    }

    private String colorStr(String color, String text) {
        return ansi ? color + text + RESET : text;
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String repeat(char c, int n) {
        return repeat(String.valueOf(c), n);
    }

    private static String repeat(String s, int n) {
        if (n <= 0) return "";
        StringBuilder sb = new StringBuilder(s.length() * n);
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }
}
