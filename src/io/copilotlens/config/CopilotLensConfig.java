package io.copilotlens.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * Config lookup chain (highest priority first):
 *   1. Environment variable  COPILOT_LENS_<KEY>
 *   2. Project config         <project-dir>/config.properties
 *   3. User config            ~/.copilot-lens/config.properties
 *   4. Hard-coded defaults
 *
 * Config keys:
 *   log.vscode            VSCode output_logging glob
 *   log.idea              IntelliJ idea.log glob
 *   log.cursor            Cursor output_logging glob (VSCode-fork)
 *   log.windsurf          Windsurf output_logging glob (Codeium VSCode-fork)
 *   state.dir             Where to keep the parsed request cache
 *   cache.enabled         Cache parsed requests across runs
 *   chatsession.enabled   Read VSCode chat sessions (tokens, prompts, tools)
 *   chatsession.maxBytes  Skip session JSON files larger than this many bytes
 */
public class CopilotLensConfig {

    private static final Path DEFAULT_HOME = Paths.get(
            System.getProperty("user.home"), ".copilot-lens");
    private static final Path USER_CONFIG = DEFAULT_HOME.resolve("config.properties");

    private final Properties props = new Properties();

    private CopilotLensConfig() {
        // Hard-coded baseline defaults
        // VSCode: search both the old "output_logging" convention (used when
        // verbose log is enabled via F1 -> Set Log Level) AND the new
        // per-extension log path produced by GitHub Copilot Chat.
        props.setProperty("log.vscode",
                "${APPDATA}/Code/logs/**/output_logging*.log,"
              + "${APPDATA}/Code/logs/**/GitHub.copilot-chat/GitHub Copilot Chat.log");
        props.setProperty("log.idea", "${LOCALAPPDATA}/JetBrains/**/log/idea.log");
        // Cursor: VSCode-fork; aynı extension-host log konvansiyonu
        props.setProperty("log.cursor", "${APPDATA}/Cursor/logs/**/output_logging*.log");
        // Windsurf: Codeium'un VSCode-fork'u; generic output_logging_*.log kullanılır.
        // Cascade AI'ın kendi iç logu (Lifeguard.log) serbest formatlı olduğu için
        // parse edilmez — sadece GitHub Copilot Chat benzeri extension logları okunur.
        props.setProperty("log.windsurf", "${APPDATA}/Windsurf/logs/**/output_logging*.log");
        props.setProperty("state.dir", DEFAULT_HOME.toString());
        props.setProperty("cache.enabled", "true");
        // VSCode chat sessions carry the token counts the logs lack.
        props.setProperty("chatsession.enabled", "true");
        // 200 MB cap matches pavanvamsi3/copilot-lens's MAX_FILE_SIZE; tunable
        // down for low-memory machines.
        props.setProperty("chatsession.maxBytes", "209715200");

        // Copilot CLI session-state reader (real token counts).
        props.setProperty("cli.enabled", "true");
        props.setProperty("cli.sessions",
                Paths.get(System.getProperty("user.home"), ".copilot", "session-state").toString());

        // allx CLI audit log and prompt history.
        props.setProperty("allx.enabled", "true");
        props.setProperty("allx.home",
                Paths.get(System.getProperty("user.home"), ".allx").toString());

        // Layer 3: user-level config (~/.copilot-lens/config.properties)
        if (Files.exists(USER_CONFIG)) {
            loadFrom(USER_CONFIG);
        }

        // Layer 2: project-level config (./config.properties, relative to cwd)
        Path projectConfig = Paths.get("config.properties");
        if (Files.exists(projectConfig)) {
            loadFrom(projectConfig);
        }
    }

    private void loadFrom(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            Properties p = new Properties();
            p.load(in);
            // Merge: file values override current defaults
            for (String key : p.stringPropertyNames()) {
                String value = p.getProperty(key).trim();
                if (!value.isEmpty() && !value.startsWith("#")) {
                    props.setProperty(key, value);
                }
            }
        } catch (IOException ignored) {
            // skip unreadable config
        }
    }

    public static CopilotLensConfig load() {
        return new CopilotLensConfig();
    }

    public String get(String key) {
        // Layer 1: env var
        String envKey = "COPILOT_LENS_" + key.toUpperCase().replace('.', '_');
        String envVal = System.getenv(envKey);
        if (envVal != null && !envVal.isEmpty()) return expand(envVal);
        // Layer 2-4: properties (with ${VAR} expansion)
        return expand(props.getProperty(key, ""));
    }

    public boolean getBool(String key) {
        return Boolean.parseBoolean(get(key));
    }

    public Path getPath(String key) {
        return Paths.get(get(key));
    }

    public Path getStateDir() {
        Path dir = Paths.get(get("state.dir"));
        if (!Files.exists(dir)) {
            try { Files.createDirectories(dir); } catch (IOException ignored) {}
        }
        return dir;
    }

    public Path getCacheFile() {
        return getStateDir().resolve("cache.json");
    }

    public static Path getHomeDir() {
        return DEFAULT_HOME;
    }

    /**
     * Expand ${VAR} placeholders using system env (read-only).
     */
    private String expand(String value) {
        if (value == null || !value.contains("${")) return value;
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < value.length()) {
            int start = value.indexOf("${", i);
            if (start < 0) { out.append(value, i, value.length()); break; }
            out.append(value, i, start);
            int end = value.indexOf('}', start);
            if (end < 0) { out.append(value, start, value.length()); break; }
            String varName = value.substring(start + 2, end);
            String envVal = System.getenv(varName);
            if (envVal == null) envVal = System.getProperty(
                    varName.equals("HOME") ? "user.home" : varName.toLowerCase());
            out.append(envVal != null ? envVal : "");
            i = end + 1;
        }
        return out.toString();
    }

    /** Write default project-level config (used by `copilot-lens init`). */
    public static void writeDefault() throws IOException {
        String content = """
            # copilot-lens configuration (project-level)
            #
            # This file lives inside the project so each project can pin its own IDE log paths.
            # Values here override the user-level fallback at ~/.copilot-lens/config.properties.
            #
            # After editing, just re-run `copilot-lens` -- no restart needed.

            # --- IDE-specific Copilot log paths ---
            # Glob patterns, ** = recursive directory walk.
            # Variables like ${APPDATA}, ${LOCALAPPDATA}, ${HOME} are expanded at runtime
            # (do NOT set them yourself -- read them from your shell if you need the value).

            # VSCode Copilot log (Windows default)
            # Every file matched by the comma-separated patterns is read.
            #
            # Pattern 1 (legacy, optional): %APPDATA%\\Code\\logs\\<...>\\exthost\\output_logging_*.log
            #   Appears only AFTER you enable verbose log via F1 -> Set Log Level.
            #   Older Copilot extension versions used this convention.
            #
            # Pattern 2 (current, default): %APPDATA%\\Code\\logs\\<...>\\exthost\\GitHub.copilot-chat\\GitHub Copilot Chat.log
            #   Always present once GitHub Copilot Chat extension is installed.
            #   New format (extension >= 0.60) log includes [fetchCompletions] URLs,
            #   ccreq model/provider/latency, but no token counts.
            log.vscode=${APPDATA}/Code/logs/**/output_logging*.log,${APPDATA}/Code/logs/**/GitHub.copilot-chat/GitHub Copilot Chat.log

            # IntelliJ IDEA Copilot log (Windows default)
            # Resolves to: %LOCALAPPDATA%\\JetBrains\\<variant><version>\\log\\idea.log
            # This glob matches every installed JetBrains product (IntelliJ IDEA,
            # IDEA Community, AppCode, etc.); all matching files are read.
            log.idea=${LOCALAPPDATA}/JetBrains/**/log/idea.log

            # Cursor (VSCode-fork) Copilot log (Windows default)
            # Same extension-host log convention as VSCode; only the appdata directory differs.
            log.cursor=${APPDATA}/Cursor/logs/**/output_logging*.log

            # Windsurf (Codeium VSCode-fork) Copilot log (Windows default)
            # Cascade AI'in kendi ic logu (Lifeguard.log) serbest formatli,
            # bu yuzden parse edilmez — sadece extension-host logu kullanilir.
            log.windsurf=${APPDATA}/Windsurf/logs/**/output_logging*.log

            # --- Tool behavior ---

            # Where to keep the parsed request cache
            state.dir=${HOME}/.copilot-lens

            # Cache parsed requests per log file (unchanged files are not parsed again)
            cache.enabled=true

            # --- VSCode chat sessions ---
            # Token counts and tool calls per chat turn, from
            # %APPDATA%/Code/User/workspaceStorage/<wsId>/chatSessions/.
            # Windows only. Files above maxBytes are skipped.
            chatsession.enabled=true
            chatsession.maxBytes=209715200

            # --- Copilot CLI ---
            # Token usage from ~/.copilot/session-state/*/events.jsonl.
            cli.enabled=true
            # cli.sessions=C:/Users/<you>/.copilot/session-state

            # --- allx CLI ---
            # Token usage, tools and prompts from ~/.allx.
            allx.enabled=true
            # allx.home=C:/Users/<you>/.allx
            """;
        Files.writeString(Paths.get("config.properties"), content);
    }
}
