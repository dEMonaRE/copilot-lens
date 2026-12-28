package io.copilotlens;

import io.copilotlens.analyzer.Discoverer;
import io.copilotlens.analyzer.Discoverer.Finding;
import io.copilotlens.analyzer.EffectivenessScorer;
import io.copilotlens.analyzer.LogCache;
import io.copilotlens.analyzer.StatsAggregator;
import io.copilotlens.analyzer.StatsAggregator.Report;
import io.copilotlens.analyzer.TokenCounter;
import io.copilotlens.analyzer.TrendAggregator;
import io.copilotlens.analyzer.TrendAggregator.Period;
import io.copilotlens.analyzer.TrendAggregator.TrendPoint;
import io.copilotlens.config.CopilotLensConfig;
import io.copilotlens.detector.IdeDetector;
import io.copilotlens.detector.McpScanner;
import io.copilotlens.parser.AllxParser;
import io.copilotlens.parser.CopilotCliParser;
import io.copilotlens.parser.CopilotRequest;
import io.copilotlens.parser.IntelliJParser;
import io.copilotlens.parser.LogParser;
import io.copilotlens.parser.VsCodeForkParser;
import io.copilotlens.parser.VsCodeParser;
import io.copilotlens.parser.VsCodeChatParser;
import io.copilotlens.reporter.CliReporter;
import io.copilotlens.reporter.DashboardReporter;
import io.copilotlens.reporter.HtmlReporter;
import io.copilotlens.reporter.JsonReporter;
import io.copilotlens.snapshot.Snapshot;
import io.copilotlens.snapshot.SnapshotStore;
import io.copilotlens.util.DebugLog;
import io.copilotlens.watch.LogWatcher;

import java.nio.file.Files;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * copilot-lens CLI entry point.
 *
 * Commands (RTK feature parity):
 *   copilot-lens                  One-shot summary (console only; --full for details)
 *   copilot-lens gain             Daily request history
 *   copilot-lens gain --history   Daily history trend
 *   copilot-lens discover         Most expensive patterns
 *   copilot-lens watch            Live terminal dashboard
 *   copilot-lens export json      JSON export
 *   copilot-lens report           HTML-only report
 *   copilot-lens snapshot         Persist today's totals
 *   copilot-lens trend            ASCII trend from snapshots
 *   copilot-lens init             Write default project config
 *   copilot-lens install          Copy wrapper to ~/.local/bin
 *
 * Options:
 *   --ide=vscode|idea|auto   IDE selection (default: auto)
 *   --log=<path>             Manual log file
 *   --period=daily|weekly|monthly   Trend grouping (default: daily)
 *   --days=N                 Summary window (default: 7) / trend buckets (default: 30)
 *   --full                   Detailed report after the summary
 *   --no-ansi                Disable color
 *   --help                   Help
 */
public class Main {

    public static void main(String[] args) {
        // The JVM default is the ANSI code page on Windows (cp1254), which garbles
        // box characters and non-ASCII prompt titles.
        System.setOut(new java.io.PrintStream(new java.io.BufferedOutputStream(
                new java.io.FileOutputStream(java.io.FileDescriptor.out)), true,
                java.nio.charset.StandardCharsets.UTF_8));
        try {
            Args params = Args.parse(args);

            if (params.help) {
                printHelp();
                return;
            }

            DebugLog.info("command=" + params.command + " ide=" + params.ide +
                    " log=" + (params.logFile == null ? "<auto>" : params.logFile));

            switch (params.command) {
                case LOG, GAIN, REPORT -> runReport(params);
                case WATCH -> runWatch(params);
                case DISCOVER -> runDiscover(params);
                case EXPORT -> runExport(params);
                case INIT -> runInit(params);
                case SNAPSHOT -> runSnapshot(params);
                case TREND -> runTrend(params);
                case INSTALL -> runInstall(params);
                case SCORE -> runScore(params);
                case MCP -> runMcp(params);
                case SEARCH -> runSearch(params);
                case COST -> runCost(params);
            }
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            DebugLog.error("uncaught exception: " + e.getMessage(), e);
            if (DebugLog.isEnabled() || Boolean.getBoolean("copilot-lens.debug")) {
                e.printStackTrace();
                System.err.println("(stack trace logged to ~/.copilot-lens/debug.log)");
            }
            System.exit(1);
        }
    }

    static void runReport(Args params) throws Exception {
        List<CopilotRequest> requests = loadRequests(params);

        Report report = new StatsAggregator().aggregate(requests);
        CliReporter cli = new CliReporter(!params.noAnsi);

        if (params.history || params.command == Args.Command.GAIN) {
            cli.printHistory(report);
            return;
        }

        EffectivenessScorer.Score score = score(requests);
        DashboardReporter dashboard = new DashboardReporter(!params.noAnsi);
        int days = params.daysSet ? Math.max(1, Math.min(90, params.days)) : 7;
        dashboard.print(DashboardReporter.summarize(requests, LocalDate.now(), days), score);
        if (params.full) {
            cli.printDetails(report);
        }

        // Only write HTML when 'report' command is explicitly used.
        // Default run is console-only — avoids Windows auto-opening the file.
        if (params.command == Args.Command.REPORT) {
            Path htmlOut = Paths.get("copilot-lens-report.html");
            new HtmlReporter().write(report, score, days, htmlOut);
            System.out.println("HTML report: " + htmlOut.toAbsolutePath());
        }
    }

    private static EffectivenessScorer.Score score(List<CopilotRequest> requests) {
        List<String> configuredMcps;
        try { configuredMcps = new McpScanner().configuredNames(); }
        catch (NoClassDefFoundError | Exception e) { configuredMcps = List.of(); }
        return new EffectivenessScorer().score(requests, configuredMcps);
    }

    /**
     * Everything the reporting commands work on: IDE logs, VSCode chat
     * sessions, Copilot CLI sessions and allx logs, in time order. {@code --log}
     * reads only that file.
     */
    static List<CopilotRequest> loadRequests(Args params) throws Exception {
        CopilotLensConfig cfg = CopilotLensConfig.load();
        CopilotCliParser cliParser = new CopilotCliParser();
        List<CopilotRequest> cli = new ArrayList<>();
        if (params.logFile == null && cfg.getBool("cli.enabled")
                && (params.ide == Args.Ide.IDE_AUTO || params.ide == Args.Ide.IDE_CLI)) {
            cli = cliParser.parseAll(cfg.getPath("cli.sessions"));
        }
        if (params.logFile == null && cfg.getBool("allx.enabled")
                && (params.ide == Args.Ide.IDE_AUTO || params.ide == Args.Ide.IDE_CLI)) {
            cli.addAll(new AllxParser().parse(cfg.getPath("allx.home")));
        }

        List<CopilotRequest> all = new ArrayList<>();
        if (params.ide != Args.Ide.IDE_CLI) {
            List<LogFile> logs = List.of();
            try {
                logs = resolveLogs(params);
            } catch (RuntimeException e) {
                if (cli.isEmpty()) throw e;
            }
            LogCache cache = params.logFile == null && cfg.getBool("cache.enabled")
                    ? new LogCache(cfg.getCacheFile()) : null;
            for (LogFile log : logs) {
                try {
                    LogParser parser = createParser(log.ide());
                    all.addAll(cache == null ? parser.parse(log.path()) : cache.parse(log.path(), parser));
                } catch (java.io.IOException e) {
                    if (params.logFile != null) throw e;
                    System.err.println("[log] skipped " + log.path() + ": " + e.getMessage());
                }
            }
            removeLoggedCliCalls(all, cliParser.customCalls());
            if (params.logFile == null
                    && (params.ide == Args.Ide.IDE_AUTO || params.ide == Args.Ide.IDE_VSCODE)) {
                List<CopilotRequest> chat = loadChatSessions(cfg, cache);
                removeLoggedChatCalls(all, chat);
                all.addAll(chat);
            }
            if (cache != null) cache.save();
        }
        all.addAll(cli);
        all.sort(java.util.Comparator.comparing(CopilotRequest::timestamp));
        return all;
    }

    record LogFile(Path path, Args.Ide ide) {}

    /**
     * VSCode writes a wrapper log line for every custom-endpoint model call the
     * agent host makes; those calls are already counted by the CLI records.
     * Drops one matching log entry per call.
     */
    static void removeLoggedCliCalls(List<CopilotRequest> logged,
                                     List<CopilotCliParser.CustomCall> calls) {
        removeMatching(logged, calls, r -> "copilotLanguageModelWrapper".equals(r.provider()), 5);
    }

    /**
     * The VSCode log has one line per LLM call, without tokens. Calls that are
     * also a chat session round are counted from the session file.
     */
    static void removeLoggedChatCalls(List<CopilotRequest> logged, List<CopilotRequest> chat) {
        List<CopilotCliParser.CustomCall> calls = chat.stream()
                .filter(r -> r.model() != null)
                .sorted(java.util.Comparator.comparing(CopilotRequest::timestamp))
                .map(r -> new CopilotCliParser.CustomCall(r.timestamp(), r.model()))
                .toList();
        // The log line is written when the response ends, after the round starts.
        removeMatching(logged, calls, r -> r.ide() == CopilotRequest.Ide.VSCODE, 15);
    }

    /** Drops at most one eligible log entry of the same model per call. */
    private static void removeMatching(List<CopilotRequest> logged,
                                       List<CopilotCliParser.CustomCall> calls,
                                       java.util.function.Predicate<CopilotRequest> eligible,
                                       int secondsAfter) {
        if (calls.isEmpty()) return;
        java.util.Map<String, java.util.TreeMap<java.time.LocalDateTime,
                java.util.ArrayDeque<CopilotRequest>>> byModel = new java.util.HashMap<>();
        for (CopilotRequest r : logged) {
            if (r.model() == null || !eligible.test(r)) continue;
            byModel.computeIfAbsent(r.model(), k -> new java.util.TreeMap<>())
                    .computeIfAbsent(r.timestamp(), k -> new java.util.ArrayDeque<>())
                    .add(r);
        }
        java.util.Set<CopilotRequest> duplicates =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (CopilotCliParser.CustomCall call : calls) {
            var times = byModel.get(call.model());
            if (times == null) continue;
            var t = call.timestamp().withNano(0);
            var near = times.ceilingEntry(t.minusSeconds(5));
            if (near == null || near.getKey().isAfter(t.plusSeconds(secondsAfter))) continue;
            duplicates.add(near.getValue().poll());
            if (near.getValue().isEmpty()) times.remove(near.getKey());
        }
        logged.removeIf(duplicates::contains);
    }

    static void runWatch(Args params) throws Exception {
        if (params.ide == Args.Ide.IDE_CLI) {
            throw new IllegalArgumentException("watch follows IDE log files; it does not support --ide=cli");
        }
        LogFile log = resolveLogs(params).stream()
                .max(java.util.Comparator.comparingLong(l -> l.path().toFile().lastModified()))
                .orElseThrow();
        new LogWatcher(log.path(), createParser(log.ide()), new CliReporter(!params.noAnsi)).watch();
    }

    static void runInit(Args params) throws Exception {
        // Project-level config (cwd) takes priority; init creates it there.
        // User-level config (~/.copilot-lens/config.properties) is only used as
        // a fallback when no project config exists, and is not touched by init.
        Path configFile = Paths.get("config.properties");

        // Idempotent: skip if already exists to avoid triggering Windows file
        // association prompts when the .properties file gets recreated.
        if (Files.exists(configFile)) {
            System.out.println("Config already exists: " + configFile.toAbsolutePath());
            System.out.println("Edit it manually to change IDE log paths or tool settings.");
            System.out.println("Delete it first if you want to regenerate with new defaults.");
            return;
        }

        CopilotLensConfig.writeDefault();
        System.out.println("Project config written: " + configFile.toAbsolutePath());
        System.out.println("Edit to override IDE log paths and tool settings.");
    }

    /**
     * Install the wrapper into ~/.local/bin so `copilot-lens` is runnable
     * from anywhere on PATH. Equivalent to the old install.sh but goes
     * through the standard wrapper so output stays in the current terminal.
     */
    static void runInstall(Args params) throws Exception {
        // Find wrapper source: same directory the JVM was launched from.
        Path projectRoot = locateProjectRoot();
        Path wrapperSrc = projectRoot.resolve("copilot-lens.sh");
        if (!Files.exists(wrapperSrc)) {
            System.err.println("ERROR: wrapper not found: " + wrapperSrc);
            System.err.println("Run from the copilot-lens project root.");
            System.exit(1);
        }

        Path home = Paths.get(System.getProperty("user.home"));
        Path installDir = home.resolve(".local").resolve("bin");
        Files.createDirectories(installDir);
        Path wrapperDst = installDir.resolve("copilot-lens");

        // Replace existing file or symlink
        try { Files.delete(wrapperDst); } catch (java.nio.file.NoSuchFileException ignored) {}

        Files.copy(wrapperSrc, wrapperDst, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        // Ensure executable bit (best-effort on Windows)
        wrapperDst.toFile().setExecutable(true, false);

        System.out.println("OK Installed: " + wrapperDst);
        System.out.println("   (from " + wrapperSrc + ")");

        // PATH check + .bashrc update
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null && pathEnv.contains(";" + installDir.toString())
                            || (pathEnv != null && pathEnv.startsWith(installDir.toString()))) {
            System.out.println("OK " + installDir + " is already in PATH");
        } else {
            Path bashrc = home.resolve(".bashrc");
            if (Files.exists(bashrc)) {
                String marker = "# copilot-lens PATH";
                String existing = Files.readString(bashrc);
                if (!existing.contains(marker)) {
                    String append = System.lineSeparator()
                                   + marker + System.lineSeparator()
                                   + "export PATH=\"$HOME/.local/bin:$PATH\"" + System.lineSeparator();
                    Files.writeString(bashrc, append,
                            java.nio.file.StandardOpenOption.APPEND);
                    System.out.println("OK PATH updated in " + bashrc);
                    System.out.println("   Activate with: source " + bashrc);
                } else {
                    System.out.println("OK PATH entry already present in " + bashrc);
                }
            } else {
                System.out.println("WARN No ~/.bashrc found. Add manually:");
                System.out.println("   export PATH=\"$HOME/.local/bin:$PATH\"");
            }
        }

        System.out.println();
        System.out.println("Install complete. Test with:");
        System.out.println("  copilot-lens --help");
    }

    /**
     * Locate the project root by searching upward from cwd for
     * {@code lib/jtokkit-*.jar} (the same convention the bash wrapper uses).
     */
    static Path locateProjectRoot() {
        Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            Path lib = dir.resolve("lib");
            if (Files.isDirectory(lib)) {
                try (var s = Files.list(lib)) {
                    if (s.anyMatch(p -> p.getFileName().toString().startsWith("jtokkit-"))) {
                        return dir;
                    }
                } catch (Exception ignored) {}
            }
            dir = dir.getParent();
        }
        return Paths.get(System.getProperty("user.dir")).toAbsolutePath();
    }

    static void runDiscover(Args params) throws Exception {
        List<CopilotRequest> requests = loadRequests(params);

        Discoverer d = new Discoverer();
        List<Finding> findings = d.analyze(requests);

        System.out.println("Discovery Report");
        System.out.println();
        System.out.println("=".repeat(64));
        if (findings.isEmpty()) {
            System.out.println("No significant issues detected.");
            return;
        }
        for (int i = 0; i < findings.size(); i++) {
            Finding f = findings.get(i);
            System.out.printf(Locale.ROOT, "%n[%d] %s%n", i + 1, f.title());
            System.out.printf(Locale.ROOT, "    %s%n", f.detail());
            System.out.printf(Locale.ROOT, "    Severity: %.1f%n", f.severity());
        }
        System.out.println();
        System.out.println("=".repeat(64));
        System.out.println("Suggestions:");
        System.out.println("  - Reduce number of open files in IDE");
        System.out.println("  - Close .md files (agents.md, claude.md, business docs)");
        System.out.println("  - Prefer inline suggestions over Chat");
        System.out.println("  - Use #selection in custom commands, don't paste whole files");
    }

    /**
     * P2.1: dedicated score command. Same parse+enrich+score path as
     * runReport, but stops at printScore so the full report doesn't repeat.
     */
    static void runScore(Args params) throws Exception {
        new CliReporter(!params.noAnsi).printScore(score(loadRequests(params)));
    }

    /**
     * P2.3: list configured MCP servers and how often each was invoked
     * across all chat-session turns in this parse.
     */
    static void runMcp(Args params) throws Exception {
        List<CopilotRequest> requests = loadRequests(params);

        java.util.Map<String, Integer> invoked = McpScanner.invocations(requests);

        List<McpScanner.McpServer> servers = new McpScanner().scanAll();
        System.out.println("Configured MCP servers");
        System.out.println("-----------------------");
        if (servers.isEmpty()) {
            System.out.println("  (none configured)");
            System.out.println();
            System.out.println("Add MCP server entries to one of:");
            System.out.println("  ~/.copilot/mcp-config.json");
            System.out.println("  ~/.vscode/mcp.json");
            System.out.println("  %APPDATA%\\Code\\User\\mcp.json");
            System.out.println("  ~/.allx/config.json");
            System.out.println("  <project>/.vscode/mcp.json");
            return;
        }
        for (McpScanner.McpServer s : servers) {
            int count = invoked.getOrDefault(McpScanner.key(s.name()), 0);
            String suffix = count == 0 ? "(unused)" : "invoked " + count + "x";
            String src = s.sourceFile() != null ? s.sourceFile().getFileName().toString() : "?";
            System.out.printf("  %-20s %-30s %s%n", s.name(), src, suffix);
        }
    }

    /**
     * P2.2: substring search across prompt text, response text, and summary.
     * Cheap scan over already-collected fields; no index.
     */
    static void runSearch(Args params) throws Exception {
        if (params.query == null || params.query.isBlank()) {
            System.err.println("Usage: copilot-lens search \"<query>\" [--limit=N] [--ide=...]");
            System.exit(1);
        }

        List<CopilotRequest> requests = loadRequests(params);

        List<io.copilotlens.analyzer.SearchIndex.SearchHit> hits =
                new io.copilotlens.analyzer.SearchIndex().search(requests, params.query, params.limit);

        if (hits.isEmpty()) {
            System.out.println("No matches for \"" + params.query + "\".");
            boolean hasSession = requests.stream().anyMatch(CopilotRequest::hasSessionContent);
            if (!hasSession) {
                System.out.println();
                System.out.println("Note: only IDE logs were searched.");
                System.out.println("Set chatsession.enabled=true (Windows only)");
                System.out.println("to enable full-prompt searches.");
            }
            return;
        }
        System.out.printf("Found %d match(es) for \"%s\":%n%n", hits.size(), params.query);
        for (var h : hits) {
            System.out.printf("[%s] %s  %s%n",
                    h.request().timestamp(),
                    ideBadgeShort(h.request().ide()),
                    h.field());
            System.out.println("  ..." + highlight(h.snippet(), params.query) + "...");
            System.out.println();
        }
    }

    /** Short IDE badge (no padding) for inline use. */
    private static String ideBadgeShort(CopilotRequest.Ide ide) {
        return switch (ide) {
            case VSCODE   -> "VSCode";
            case INTELLIJ -> "IDEA";
            case CURSOR   -> "Cursor";
            case WINDSURF -> "Wndsrf";
            case CLI      -> "CLI";
        };
    }

    /** Highlight the query substring with ANSI yellow bold in {@code text}. */
    private static String highlight(String text, String query) {
        if (text == null || query == null || query.isEmpty()) return text == null ? "" : text;
        StringBuilder out = new StringBuilder(text.length() + 16);
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        String q = query.toLowerCase(java.util.Locale.ROOT);
        int i = 0;
        while (i < text.length()) {
            int idx = lower.indexOf(q, i);
            if (idx < 0) {
                out.append(text, i, text.length());
                break;
            }
            out.append(text, i, idx);
            out.append("[1;33m");
            out.append(text, idx, idx + q.length());
            out.append("[0m");
            i = idx + q.length();
        }
        return out.toString();
    }

    /**
     * P2.5: provider-API cost estimation. Aggregates by period like
     * {@code trend} but uses estimated cost instead of token totals.
     */
    static void runCost(Args params) throws Exception {
        List<CopilotRequest> requests = loadRequests(params);

        io.copilotlens.analyzer.CostEstimator estimator =
                new io.copilotlens.analyzer.CostEstimator();
        List<io.copilotlens.analyzer.CostEstimator.Cost> costs = estimator.estimate(requests);

        System.out.println("Disclaimer: GitHub Copilot bills on premium requests, not tokens.");
        System.out.println("This is what you'd pay calling the provider APIs directly.");
        System.out.println();

        String periodStr = params.period != null ? params.period : "daily";
        if ("weekly".equalsIgnoreCase(periodStr)) {
            printCostTable("weekly", estimator.aggregateWeekly(costs));
        } else if ("monthly".equalsIgnoreCase(periodStr)) {
            printCostTable("monthly", estimator.aggregateMonthly(costs));
        } else {
            printCostTable("daily", estimator.aggregateDaily(costs));
        }
        java.util.Map<String, Long> unpriced = estimator.unpriced(requests);
        if (!unpriced.isEmpty()) {
            System.out.println();
            System.out.println("Counted as $0 (no price; local models like allianz-coder have none).");
            System.out.println("Set cost.input.<model> and cost.output.<model> to price them:");
            unpriced.forEach((model, tokens) -> System.out.printf("  %-30s %s tokens%n",
                    model, DashboardReporter.compact(tokens)));
        }
    }

    private static void printCostTable(String periodName,
            List<io.copilotlens.analyzer.CostEstimator.CostBreakdown> rows) {
        System.out.println("Cost by " + periodName + " period:");
        System.out.printf("  %-12s  %12s  %12s  %12s%n",
                periodName, "in $", "out $", "total $");
        if (rows.isEmpty()) {
            System.out.println("  (no data)");
            return;
        }
        for (var b : rows) {
            System.out.printf(Locale.ROOT, "  %-12s  %12.4f  %12.4f  %12.4f%n",
                    b.label(), b.inputCost(), b.outputCost(), b.totalCost());
        }
    }

    static void runExport(Args params) throws Exception {
        List<CopilotRequest> requests = loadRequests(params);

        String format = params.format != null ? params.format : "json";
        switch (format) {
            case "json" -> {
                Path output = Paths.get("copilot-lens-export.json");
                new JsonReporter().write(requests, output);
                System.out.println("Export written: " + output.toAbsolutePath());
            }
            case "sft" -> {
                if (requests.stream().noneMatch(CopilotRequest::hasSessionContent)) {
                    System.err.println("export sft needs prompt/response text.");
                    System.err.println("Enable chatsession.enabled=true in config.properties");
                    System.err.println("(chat-session reader is Windows-only).");
                    System.exit(1);
                }
                Path output = params.outPath != null
                        ? params.outPath
                        : Paths.get("copilot-lens-export.jsonl");
                int n = new io.copilotlens.analyzer.SftExporter(8_000)
                        .write(requests, output);
                System.out.println("Wrote " + n + " SFT examples to " + output.toAbsolutePath());
            }
            default -> {
                System.err.println("Unsupported format: " + format + " (use json|sft)");
                System.exit(1);
            }
        }
    }

    /**
     * Persist a Snapshot for today derived from the loaded requests.
     * The Report aggregates ALL cached requests; we filter by date so each
     * daily snapshot is self-contained and additive across runs.
     */
    static void runSnapshot(Args params) throws Exception {
        LocalDate today = LocalDate.now();
        Snapshot s = Snapshot.forDate(today, loadRequests(params));

        SnapshotStore store = new SnapshotStore();
        store.save(s);

        CliReporter cli = new CliReporter(!params.noAnsi);
        cli.printSnapshotConfirmation(s, store.dir());
    }

    static void runTrend(Args params) throws Exception {
        SnapshotStore store = new SnapshotStore();
        List<Snapshot> all = store.loadAll();
        if (all.isEmpty()) {
            System.out.println("No snapshots yet.");
            System.out.println("Run `copilot-lens snapshot` to record today's totals.");
            return;
        }

        Period period = TrendAggregator.parse(params.period);
        TrendAggregator agg = new TrendAggregator();
        List<TrendPoint> points = agg.aggregate(all, period);
        points = agg.limit(points, Math.max(1, params.days));

        CliReporter cli = new CliReporter(!params.noAnsi);
        cli.printTrend(points, period, all.size());
    }

    /** {@code --log}, or every log file of the selected IDE (all IDEs for auto). */
    static List<LogFile> resolveLogs(Args params) {
        if (params.logFile != null) return List.of(new LogFile(params.logFile, params.ide));

        IdeDetector detector = new IdeDetector();
        List<LogFile> logs = new ArrayList<>();
        for (var source : List.of(
                java.util.Map.entry(Args.Ide.IDE_INTELLIJ, "log.idea"),
                java.util.Map.entry(Args.Ide.IDE_VSCODE, "log.vscode"),
                java.util.Map.entry(Args.Ide.IDE_CURSOR, "log.cursor"),
                java.util.Map.entry(Args.Ide.IDE_WINDSURF, "log.windsurf"))) {
            if (params.ide != Args.Ide.IDE_AUTO && params.ide != source.getKey()) continue;
            for (Path path : detector.findLogs(source.getValue())) {
                logs.add(new LogFile(path, source.getKey()));
            }
        }

        if (logs.isEmpty()) {
            String msg = "Log file not found.\n";
            msg += "  Pass --log=<path> manually, then enable verbose log\n";
            msg += "  for the IDE you use. See docs/LOG_ACTIVATION.md for\n";
            msg += "  VSCode, IntelliJ, Windsurf, and Cursor setup steps.";
            throw new RuntimeException(msg);
        }
        return logs;
    }

    /**
     * One record per LLM call of every VSCode chat session, which is where
     * VSCode keeps the token counts. Gated by {@code chatsession.enabled}.
     */
    static List<CopilotRequest> loadChatSessions(CopilotLensConfig cfg, LogCache cache) {
        String appdata = System.getenv("APPDATA");
        if (!cfg.getBool("chatsession.enabled") || appdata == null || appdata.isEmpty()) {
            return new ArrayList<>();
        }
        long maxBytes;
        try { maxBytes = Long.parseLong(cfg.get("chatsession.maxBytes")); }
        catch (NumberFormatException e) { maxBytes = 209_715_200L; }

        VsCodeChatParser parser = new VsCodeChatParser(maxBytes);
        // A session copied to another workspace must only count once.
        java.util.Set<CopilotRequest> requests = new java.util.LinkedHashSet<>();
        for (Path file : VsCodeChatParser.findSessions(Paths.get(appdata, "Code", "User"))) {
            try {
                requests.addAll(cache == null ? parser.parse(file) : cache.parse(file, parser));
            } catch (Exception e) {
                System.err.println("[chat] skipped " + file + ": " + e.getMessage());
            }
        }
        return new ArrayList<>(requests);
    }

    static LogParser createParser(Args.Ide ide) {
        TokenCounter counter = new TokenCounter();
        return switch (ide) {
            case IDE_INTELLIJ -> new IntelliJParser(counter);
            case IDE_CURSOR -> new VsCodeForkParser(counter, CopilotRequest.Ide.CURSOR);
            case IDE_WINDSURF -> new VsCodeForkParser(counter, CopilotRequest.Ide.WINDSURF);
            default -> new VsCodeParser(counter);
        };
    }

    static void printHelp() {
        String help = """
            copilot-lens - GitHub Copilot Token & Premium Analyzer

            Usage:
              copilot-lens [command] [options]

            Commands:
              (none)           Summary: totals, last 7 days, models, score breakdown
              gain             Daily request history
              gain --history   Daily history trend
              discover         Find most expensive usage patterns
              watch            Live monitoring (RTK 'watch' style)
              export json      JSON export
              report           Generate HTML report only
              snapshot         Persist today's totals to ~/.copilot-lens/snapshots/
              trend            ASCII trend chart from stored snapshots
              init             Write default ./config.properties (idempotent)
              install          Copy wrapper to ~/.local/bin and update PATH
              score            Print the 0-100 Effectiveness Score
              mcp              List configured MCP servers + invocation counts
              search "<q>"     Substring search over prompt/response text
              cost             Provider-API cost estimate (--period=...)
              export sft       OpenAI chat-format JSONL (Windows only)

            Options:
              --ide=vscode|idea|cursor|windsurf|cli|auto   IDE selection (default: auto)
              --log=<path>             Manual log file
              --period=daily|weekly|monthly   Trend grouping (default: daily)
              --days=N                 Summary window (default: 7) / trend buckets (default: 30)
              --full                   Detailed report: CLI cache/premium, trend, latency,
                                       top requests, hours
              --limit=N                Max search hits (default: 20)
              --out=<path>             Output file (export sft)
              --no-ansi                Disable colored terminal output
              --help, -h               Show this help

            Examples:
              copilot-lens
              copilot-lens --days=30
              copilot-lens --full
              copilot-lens watch --ide=idea
              copilot-lens --ide=cursor
              copilot-lens --ide=windsurf
              copilot-lens discover
              copilot-lens gain --history
              copilot-lens snapshot
              copilot-lens trend --period=weekly --days=12
              copilot-lens trend --period=monthly
              copilot-lens export json
              copilot-lens score
              copilot-lens mcp
              copilot-lens search "auth" --limit=5
              copilot-lens cost --period=weekly
              copilot-lens export sft --out=demo.jsonl
              copilot-lens install
              copilot-lens --log=/path/to/custom.log

            Enable verbose log: see docs/LOG_ACTIVATION.md
            (covers VSCode, IntelliJ, Cursor, Windsurf)
            """;
        System.out.println(help);
    }
}
