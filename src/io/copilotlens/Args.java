package io.copilotlens;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * CLI argüman parsing. Komutlar ve flag'ler burada tanımlı.
 * RTK uyumlu isimlendirme: gain, gain --history, discover, proxy, watch.
 */
public class Args {

    public enum Command { LOG, WATCH, GAIN, DISCOVER, EXPORT, REPORT, INIT, SNAPSHOT, TREND, INSTALL, SCORE, MCP, SEARCH, COST }
    public enum Ide { IDE_AUTO, IDE_VSCODE, IDE_INTELLIJ, IDE_CURSOR, IDE_WINDSURF, IDE_CLI }

    public Command command = Command.LOG;
    public Ide ide = Ide.IDE_AUTO;
    public Path logFile;
    public boolean noAnsi = false;
    public boolean help = false;
    public boolean history = false;
    public String format;
    public String period = "daily";
    public int days = 30;
    public boolean daysSet = false;
    public boolean full = false;
    public String query;
    public int limit = 20;
    public java.nio.file.Path outPath;

    public static Args parse(String[] argv) {
        Args a = new Args();

        for (int i = 0; i < argv.length; i++) {
            String arg = argv[i];
            switch (arg) {
                case "watch" -> a.command = Command.WATCH;
                case "gain" -> a.command = Command.GAIN;
                case "discover" -> a.command = Command.DISCOVER;
                case "init" -> a.command = Command.INIT;
                case "install" -> a.command = Command.INSTALL;
                case "snapshot" -> a.command = Command.SNAPSHOT;
                case "trend" -> a.command = Command.TREND;
                case "score" -> a.command = Command.SCORE;
                case "mcp" -> a.command = Command.MCP;
                case "cost" -> a.command = Command.COST;
                case "search" -> {
                    a.command = Command.SEARCH;
                    if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
                        a.query = argv[++i];
                    }
                }
                case "export" -> {
                    a.command = Command.EXPORT;
                    if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
                        a.format = argv[++i];
                    }
                }
                case "report" -> a.command = Command.REPORT;
                case "--no-ansi" -> a.noAnsi = true;
                case "--help", "-h" -> a.help = true;
                case "--history" -> a.history = true;
                case "--full" -> a.full = true;
                default -> {
                    if (arg.startsWith("--ide=")) {
                        String val = arg.substring(6).toLowerCase();
                        a.ide = switch (val) {
                            case "vscode", "vsc", "code" -> Ide.IDE_VSCODE;
                            case "idea", "intellij", "jetbrains" -> Ide.IDE_INTELLIJ;
                            case "cursor" -> Ide.IDE_CURSOR;
                            case "windsurf", "codeium" -> Ide.IDE_WINDSURF;
                            case "cli" -> Ide.IDE_CLI;
                            default -> Ide.IDE_AUTO;
                        };
                    } else if (arg.startsWith("--log=")) {
                        a.logFile = Paths.get(arg.substring(6));
                    } else if (arg.startsWith("--period=")) {
                        a.period = arg.substring(9).toLowerCase();
                    } else if (arg.startsWith("--days=")) {
                        try {
                            a.days = Integer.parseInt(arg.substring(7));
                            a.daysSet = true;
                        } catch (NumberFormatException ignored) {
                            a.days = 30;
                        }
                    } else if (arg.startsWith("--limit=")) {
                        try {
                            a.limit = Integer.parseInt(arg.substring(8));
                        } catch (NumberFormatException ignored) {
                            a.limit = 20;
                        }
                    } else if (arg.startsWith("--out=")) {
                        a.outPath = Paths.get(arg.substring(6));
                    }
                }
            }
        }
        return a;
    }
}
