package io.copilotlens.reporter;

import io.copilotlens.analyzer.EffectivenessScorer.CategoryScore;
import io.copilotlens.analyzer.EffectivenessScorer.Score;
import io.copilotlens.parser.CopilotRequest;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** The default short view: all-time totals, the recent days and the models. */
public class DashboardReporter {

    /** Summed usage of a day, a model or a whole period. */
    public static final class Usage {
        public long requests;
        public long input;
        public long output;

        public long total() { return input + output; }

        void add(CopilotRequest r) {
            requests += r.requestCount();
            input += r.inputTokens();
            output += r.outputTokens();
        }

        void add(Usage u) {
            requests += u.requests;
            input += u.input;
            output += u.output;
        }
    }

    public record Summary(Usage all, Usage recent, LocalDate firstDay, LocalDate lastDay,
                          int activeDays, long noTokenRequests, double premiumRequests,
                          Map<LocalDate, Usage> recentDays, Map<String, Usage> models,
                          Map<String, Usage> recentModels, Map<String, Usage> sources,
                          Map<String, Usage> recentSources) {}

    private static final int WIDTH = 74;
    private static final int MAX_MODELS = 8;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE MM-dd", Locale.ENGLISH);

    private static final String CYAN = "36";
    private static final String GREEN = "32";
    private static final String GRAY = "90";
    private static final String BOLD = "1";

    private final boolean ansi;

    public DashboardReporter(boolean ansi) {
        this.ansi = ansi;
    }

    /** {@code days} is the length of the recent window, ending today. */
    public static Summary summarize(List<CopilotRequest> requests, LocalDate today, int days) {
        Usage all = new Usage();
        Usage recent = new Usage();
        Map<LocalDate, Usage> perDay = new TreeMap<>();
        Map<String, Usage> models = new LinkedHashMap<>();
        Map<String, Usage> recentModels = new LinkedHashMap<>();
        Map<LocalDate, Usage> recentDays = new TreeMap<>();
        Map<String, Usage> sources = new LinkedHashMap<>();
        Map<String, Usage> recentSources = new LinkedHashMap<>();
        LocalDate from = today.minusDays(days - 1L);
        for (LocalDate d = from; !d.isAfter(today); d = d.plusDays(1)) {
            recentDays.put(d, new Usage());
        }
        long noTokens = 0;
        double premium = 0;
        for (CopilotRequest r : requests) {
            LocalDate day = r.timestamp().toLocalDate();
            String model = r.model() == null || r.model().isEmpty() ? "unknown" : r.model();
            all.add(r);
            perDay.computeIfAbsent(day, k -> new Usage()).add(r);
            models.computeIfAbsent(model, k -> new Usage()).add(r);
            Usage inWindow = recentDays.get(day);
            if (inWindow != null) {
                inWindow.add(r);
                recentModels.computeIfAbsent(model, k -> new Usage()).add(r);
                recentSources.computeIfAbsent(source(r), k -> new Usage()).add(r);
            }
            if (r.tokenSource() == CopilotRequest.TokenSource.NONE) noTokens += r.requestCount();
            if (r.aggregate() != null) premium += r.aggregate().premiumRequests();
            sources.computeIfAbsent(source(r), k -> new Usage()).add(r);
        }
        recentDays.values().forEach(recent::add);
        LocalDate first = perDay.isEmpty() ? today : ((TreeMap<LocalDate, Usage>) perDay).firstKey();
        LocalDate last = perDay.isEmpty() ? today : ((TreeMap<LocalDate, Usage>) perDay).lastKey();
        return new Summary(all, recent, first, last, perDay.size(), noTokens, premium,
                recentDays, models, recentModels, sources, recentSources);
    }

    static String source(CopilotRequest r) {
        if ("allx".equals(r.endpoint())) return "allx";
        return switch (r.ide()) {
            case CLI -> "Copilot CLI";
            case VSCODE -> "VS Code";
            default -> r.ide().name();
        };
    }

    public void print(Summary s, Score score) {
        header();
        if (s.all().requests == 0) {
            System.out.println("  No Copilot activity found. See docs/LOG_ACTIVATION.md");
            return;
        }
        allTime(s);
        recentDays(s);
        sources(s);
        models(s);
        scoreSection(score);
        System.out.println();
        line(GRAY, "  Details: --full   Window: --days=30   HTML: report   All commands: --help");
    }
    void header() {
        String title = "  GitHub Copilot Lens";
        String sub = "Token & Premium Usage Analyzer  ";
        line(CYAN, "┌" + "─".repeat(WIDTH - 2) + "┐");
        System.out.println(color(CYAN, "│") + color(BOLD, title)
                + " ".repeat(WIDTH - 2 - title.length() - sub.length())
                + color(GRAY, sub) + color(CYAN, "│"));
        line(CYAN, "└" + "─".repeat(WIDTH - 2) + "┘");
    }

    private void allTime(Summary s) {
        long span = ChronoUnit.DAYS.between(s.firstDay(), s.lastDay()) + 1;
        section("ALL TIME", s.firstDay() + " to " + s.lastDay() + ", active on "
                + s.activeDays() + " of " + span + " days");
        Usage a = s.all();
        row("Requests", String.format(Locale.ROOT, "%,d", a.requests));
        row("Total tokens", compact(a.total()) + "  (input " + compact(a.input)
                + " + output " + compact(a.output) + ")");
        row("Per active day", compact(a.total() / s.activeDays()) + " tokens, "
                + String.format(Locale.ROOT, "%,d", a.requests / s.activeDays()) + " requests");
        if (s.premiumRequests() > 0) {
            row("Premium requests", String.format(Locale.ROOT, "%,.0f (Copilot CLI)", s.premiumRequests()));
        }
    }

    private void recentDays(Summary s) {
        section("LAST " + s.recentDays().size() + " DAYS", null);
        line(GRAY, String.format(Locale.ROOT, "  %-10s %9s %9s %9s %9s",
                "day", "requests", "input", "output", "total"));
        long max = s.recentDays().values().stream().mapToLong(Usage::total).max().orElse(0);
        s.recentDays().forEach((day, u) -> System.out.println(usageRow(day.format(DAY), u)
                + "  " + color(GREEN, bar(u.total(), max, 18))));
        line(GRAY, "  " + "─".repeat(50));
        System.out.println(color(BOLD, usageRow("Total", s.recent())));
        long active = s.recentDays().values().stream().filter(u -> u.requests > 0).count();
        if (active > 0) {
            Usage avg = new Usage();
            avg.requests = s.recent().requests / active;
            avg.input = s.recent().input / active;
            avg.output = s.recent().output / active;
            System.out.println(usageRow("Daily avg", avg) + color(GRAY, "  (" + active + " active days)"));
        }
        if (s.premiumRequests() > 0) {
            line(GRAY, "  Copilot CLI input is counted on the day its session closes.");
        }
    }

    private String usageRow(String label, Usage u) {
        return String.format(Locale.ROOT, "  %-10s %,9d %9s %9s %9s", label, u.requests,
                compact(u.input), compact(u.output), compact(u.total()));
    }

    private void sources(Summary s) {
        section("SOURCES", "all time");
        line(GRAY, String.format(Locale.ROOT, "  %-22s %9s %8s %8s %8s %8s", "source",
                "requests", "input", "output", "total", "last " + s.recentDays().size() + "d"));
        s.sources().entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, Usage> e) -> e.getValue().total())
                        .reversed())
                .forEach(e -> {
                    Usage u = e.getValue();
                    Usage recent = s.recentSources().get(e.getKey());
                    System.out.println(String.format(Locale.ROOT, "  %-22s %,9d %8s %8s %8s %8s",
                            e.getKey(), u.requests, dash(u.input), dash(u.output), dash(u.total()),
                            dash(recent == null ? 0 : recent.total())));
                });
    }

    private void models(Summary s) {
        section("MODELS", "all time, by total tokens");
        line(GRAY, String.format(Locale.ROOT, "  %-22s %9s %8s %8s %8s %6s %8s", "model",
                "requests", "input", "output", "total", "share", "last " + s.recentDays().size() + "d"));
        List<Map.Entry<String, Usage>> sorted = new ArrayList<>(s.models().entrySet());
        sorted.sort(Comparator
                .comparingLong((Map.Entry<String, Usage> e) -> e.getValue().total())
                .thenComparingLong(e -> e.getValue().requests).reversed());
        Usage others = new Usage();
        long othersRecent = 0;
        int hidden = 0;
        for (int i = 0; i < sorted.size(); i++) {
            String name = sorted.get(i).getKey();
            Usage u = sorted.get(i).getValue();
            Usage recent = s.recentModels().get(name);
            long recentTotal = recent == null ? 0 : recent.total();
            if (i < MAX_MODELS) {
                modelRow(name, u, s.all().total(), recentTotal);
            } else {
                others.add(u);
                othersRecent += recentTotal;
                hidden++;
            }
        }
        if (hidden > 0) modelRow("other (" + hidden + " models)", others, s.all().total(), othersRecent);
        if (s.noTokenRequests() > 0) {
            line(GRAY, String.format(Locale.ROOT,
                    "  - = no token data. %,d requests are logged without tokens.", s.noTokenRequests()));
        }
    }

    private void modelRow(String name, Usage u, long allTokens, long recentTotal) {
        String label = name.length() > 22 ? name.substring(0, 21) + "…" : name;
        double share = allTokens == 0 ? 0 : 100.0 * u.total() / allTokens;
        System.out.println(String.format(Locale.ROOT, "  %-22s %,9d %8s %8s %8s %6s %8s",
                label, u.requests, dash(u.input), dash(u.output), dash(u.total()),
                u.total() == 0 ? "-" : String.format(Locale.ROOT, "%.1f%%", share),
                dash(recentTotal)));
    }

    private void scoreSection(Score score) {
        if (score == null) return;
        section("EFFECTIVENESS SCORE  " + score.total() + " / " + score.maxTotal(), null);
        for (CategoryScore c : List.of(score.promptQuality(), score.toolUtilization(),
                score.efficiency(), score.mcpUtilization(), score.engagement())) {
            System.out.println(String.format(Locale.ROOT, "  %-17s %2d/%d ", c.label(), c.score(), c.maxScore())
                    + color(GREEN, String.format("%-10s", bar(c.score(), c.maxScore(), 10)))
                    + " " + c.detail());
        }
        if (score.total() < score.maxTotal()) {
            score.tips().forEach(tip -> line(GRAY, "  - " + tip));
        }
    }

    private void section(String title, String note) {
        System.out.println();
        System.out.println("  " + color(BOLD, title) + (note == null ? "" : color(GRAY, "  " + note)));
        line(GRAY, "  " + "─".repeat(WIDTH - 2));
    }

    private void row(String label, String value) {
        System.out.println(String.format(Locale.ROOT, "  %-18s%s", label, value));
    }

    private static String dash(long tokens) {
        return tokens == 0 ? "-" : compact(tokens);
    }

    /** 950, 12.3K, 718.7M, 1.25B */
    public static String compact(long n) {
        if (n < 1_000) return Long.toString(n);
        if (n < 999_950) return String.format(Locale.ROOT, "%.1fK", n / 1e3);
        if (n < 999_950_000) return String.format(Locale.ROOT, "%.1fM", n / 1e6);
        return String.format(Locale.ROOT, "%.2fB", n / 1e9);
    }

    static String bar(long value, long max, int width) {
        if (max <= 0 || value <= 0) return "";
        return "█".repeat((int) Math.max(1, Math.round((double) width * value / max)));
    }

    private String color(String code, String text) {
        return ansi ? "\033[" + code + "m" + text + "\033[0m" : text;
    }

    private void line(String code, String text) {
        System.out.println(color(code, text));
    }
}
