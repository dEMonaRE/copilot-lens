# copilot-lens

GitHub Copilot token & premium usage analyzer for VSCode, IntelliJ IDEA, Cursor, Windsurf, and Copilot CLI.

RTK-style CLI: **read local Copilot data, show what you're spending your tokens and premium requests on.** No cloud calls, no AI service.

## Data sources

| Source | Where | Tokens |
|---|---|---|
| Copilot CLI | `~/.copilot/session-state/*/events.jsonl` | Reported by Copilot: input, output, cache, premium requests (input and premium only after the session closes) |
| VS Code chat | `User/workspaceStorage/*/chatSessions`, `User/globalStorage/emptyWindowChatSessions` | Output per turn; input is the last call of each turn, so the input total is a lower bound |
| allx CLI | `~/.allx/logs/audit*.jsonl`, `~/.allx/prompt-history.jsonl` | Reported per LLM request: input and output; also tool calls and prompts |
| IDE logs | `log.*` globs below | Usage lines when logged, BPE count when the request body is logged, otherwise unknown |

Calls found both in chat sessions or CLI sessions and in the IDE log are counted once. Requests without token data are counted but left out of token totals.

## Why

- **No cloud AI dependency** — only reads files Copilot already writes on your machine
- **BPE token counting** via jtokkit (OpenAI tiktoken Java port) where only request text is available
- **No install of external tools** — JDK 17+ is enough
- **Works in PowerShell and Git Bash**
- **One-shot, watch, history, JSON export** modes

## Prerequisites

**JDK 17+** gerekli (21 LTS önerilir — projeyi Eclipse Adoptium Temurin ile derliyoruz). Kurulu değilse veya sürüm eskiyse:

Windows PowerShell — `winget` ile:

```powershell
winget install --id EclipseAdoptium.Temurin.21.JDK
```

Windows MSI ile (winget yoksa): <https://adoptium.net/temurin/releases/?version=21> adresinden `Temurin-21-jdk_x64.msi` indirip kurun.

WSL / Ubuntu / Debian — Adoptium APT repo:

```bash
sudo apt update && sudo apt install -y wget apt-transport-https gnupg
wget -qO - https://packages.adoptium.net/artifactory/api/gpg/key/public \
  | sudo gpg --dearmor -o /usr/share/keyrings/adoptium.gpg
echo "deb [signed-by=/usr/share/keyrings/adoptium.gpg] https://packages.adoptium.net/artifamily/ubuntu $(lsb_release -sc) main" \
  | sudo tee /etc/apt/sources.list.d/adoptium.list
sudo apt update && sudo apt install -y temurin-21-jdk
```

Fedora / RHEL:

```bash
sudo dnf install -y temurin-21-jdk
```

macOS (Homebrew):

```bash
brew install --cask temurin@21
```

SDKMAN (tüm platformlar için ortak yol):

```bash
sdk install java 21-tem
```

Kurulumu doğrulayın:

```bash
java -version
# openjdk version "21.x.x" ... görmeli
```

---

## Quick Start

### 1. Projeyi edinin

**Git ile (önerilen):**

```bash
# Windows PowerShell veya WSL / Linux / macOS — hepsi aynı
git clone https://github.com/alz-ahmet-emre-zorlu/copilot-lens.git
cd copilot-lens
```

**Git yoksa (doğrudan ZIP indir):**

Windows PowerShell:

```powershell
$url = "https://github.com/alz-ahmet-emre-zorlu/copilot-lens/archive/refs/heads/master.zip"
Invoke-WebRequest -Uri $url -OutFile "copilot-lens.zip"
Expand-Archive copilot-lens.zip
cd copilot-lens-master
```

WSL / Linux / macOS:

```bash
curl -L -o copilot-lens.zip https://github.com/alz-ahmet-emre-zorlu/copilot-lens/archive/refs/heads/master.zip
unzip copilot-lens.zip
cd copilot-lens-master
```

### 2. Derleyin

```bash
# Build (downloads jtokkit jar, compiles)
./build.sh                     # Git Bash / WSL / Linux / macOS
.\build.ps1                    # PowerShell / cmd (uses current terminal)
```

### 3. Yapılandırın ve çalıştırın

```bash
# Initialize config (writes ./config.properties for IDE log paths)
./copilot-lens.sh init        # Git Bash / WSL / Linux / macOS
.\copilot-lens.ps1 init        # PowerShell

# Run (auto-detects which IDE was used most recently)
copilot-lens                   # Windows: needs the repo folder on PATH
# or
.\copilot-lens.ps1
```

On Windows, add the repo folder to your user `PATH`; `copilot-lens.cmd` then makes `copilot-lens` work in cmd and PowerShell. Do not run `install` for this: it copies the bash script without an extension, which cmd and PowerShell cannot execute.

`init` is not needed to get started: the built-in defaults match the shipped `config.properties`.

See [INSTALL.md](docs/INSTALL.md) for full setup, [USAGE.md](docs/USAGE.md) for command reference, [FEATURES.md](docs/FEATURES.md) for feature deep-dives, and [LOG_ACTIVATION.md](docs/LOG_ACTIVATION.md) for verbose-log setup (required for VSCode / IntelliJ / Cursor / Windsurf).

## Commands

| Command | What |
|---------|------|
| `copilot-lens` | Summary: all-time totals, last 7 days, models, score breakdown |
| `copilot-lens --days=30` | Same summary with a 30-day window (max 90) |
| `copilot-lens --full` | Summary plus details: CLI cache/premium, daily trend, latency, top requests, hours |
| `copilot-lens score` | Effectiveness Score breakdown with tips |
| `copilot-lens mcp` | Configured MCP servers and how often each was called |
| `copilot-lens gain --history` | Daily usage trend |
| `copilot-lens discover` | Optimization findings |
| `copilot-lens watch` | Live monitoring |
| `copilot-lens snapshot` | Persist today's totals to `~/.copilot-lens/snapshots/` |
| `copilot-lens trend` | ASCII trend chart from stored snapshots |
| `copilot-lens export json` | JSON export to file |
| `copilot-lens report` | Full HTML report with charts, models, score and cost |
| `copilot-lens init` | Write `./config.properties` in cwd (idempotent) |
| `copilot-lens install` | Copy wrapper to `~/.local/bin` and update PATH |

## Reading the summary

- **active on N of M days**: N counts the days that have at least one request. M is the calendar span from the first to the last request, so the usage does not have to be consecutive.
- **Per active day**: all-time totals divided by N. **Daily avg** under the recent days divides by the active days in that window.
- Model names containing `allianz-coder` (for example `Allianz1234/allianz-coder`) are merged into `allianz-coder`.

## Effectiveness Score

0 to 100: five categories of 20 points each. Linear categories give `20 × value / target`, rounded, capped at 20.

| Category | Measured value | Scoring |
|---|---|---|
| Prompt Quality | Average character count of the prompts typed in VS Code chat, Copilot CLI and allx (log summaries, tool rounds, autopilot and sub-agent messages and slash commands of allx are not counted) | 100+ = 20, 50 to 99 = 15, 20 to 49 = 10, under 20 = 5 |
| Tool Utilization | Number of tool calls (Copilot CLI, VS Code chat and allx) | linear, 3,000 calls = 20 (1,500 = 10) |
| Efficiency | Share of Copilot CLI input tokens served from the prompt cache. Models that never report cached tokens are left out | linear, 90% = 20 |
| MCP Utilization | Configured MCP servers that were called at least once | linear, 10 used servers = 20 (needs at least 10 configured) |
| Engagement | Days with activity in the last 30 days | linear, 20 days = 20 |

Prompt Quality and Efficiency get a neutral 10 when there is no data; MCP Utilization has no neutral value, so no used server means 0. Tool calls are counted over all time, so heavy users reach 20 quickly.

MCP servers are read from `~/.copilot/mcp-config.json`, `~/.vscode/mcp.json`, `%APPDATA%\Code\User\mcp.json`, `%APPDATA%\Code - Insiders\User\mcp.json`, `./.vscode/mcp.json`, `./.github/copilot/mcp.json` and `~/.allx/config.json`; a server listed in more than one file counts once (`-` and `_` in names are treated as the same).

## IDE Auto-Detection

By default, copilot-lens finds whichever IDE log was modified most recently. No `--ide` flag needed. Force one with `--ide=vscode`, `--ide=idea`, `--ide=cursor`, `--ide=windsurf`, or `--ide=cli` (Copilot CLI and allx only). In auto mode, CLI sessions and allx logs are always included, and VS Code chat sessions are included unless `--log` is given.

## Configuration

Project-level config at `./config.properties` (created by `init` in the current directory). Override IDE log paths without env vars:

```properties
log.vscode=${APPDATA}/Code/logs/**/output_logging*.log
log.idea=${LOCALAPPDATA}/JetBrains/**/log/idea.log
log.cursor=${APPDATA}/Cursor/logs/**/output_logging*.log
log.windsurf=${APPDATA}/Windsurf/logs/**/output_logging*.log
cache.enabled=true
cli.enabled=true
chatsession.enabled=true
allx.enabled=true
```

`init` only writes the project-level file. `~/.copilot-lens/config.properties` is a fallback consulted when no project config exists; it is never created or modified by `init`.

## Project Layout

```
copilot-lens/
├── README.md
├── build.sh                 Build script (downloads jtokkit jar)
├── build.ps1                PowerShell wrapper for build.sh (current terminal)
├── install.sh               Backward-compat thin wrapper around `install` subcommand
├── copilot-lens.sh          Bash wrapper (script source)
├── copilot-lens.ps1         PowerShell wrapper (5.1 compatible)
├── copilot-lens.cmd         Windows cmd / PATH entry point (calls the .ps1)
├── config.properties        Project-level IDE log path config
├── src/io/copilotlens/
│   ├── Main.java            CLI entry + routing
│   ├── Args.java            Argument parsing
│   ├── config/
│   │   └── CopilotLensConfig.java   Reads project + user config
│   ├── detector/
│   │   └── IdeDetector.java Glob-based IDE log discovery
│   ├── parser/
│   │   ├── CopilotRequest.java     Domain model
│   │   ├── LogParser.java          Interface
│   │   ├── VsCodeParser.java       JSON log format
│   │   ├── VsCodeForkParser.java   Cursor / Windsurf (VSCode fork)
│   │   ├── IntelliJParser.java     Plain-text log format
│   │   ├── CopilotCliParser.java   Copilot CLI events.jsonl
│   │   ├── AllxParser.java         allx CLI audit log and prompts
│   │   └── VsCodeChatParser.java   VS Code chat sessions
│   ├── analyzer/
│   │   ├── TokenCounter.java       BPE token counting (jtokkit)
│   │   ├── StatsAggregator.java    Summary statistics
│   │   ├── Discoverer.java         Optimization findings
│   │   ├── EffectivenessScorer.java 0-100 score
│   │   └── LogCache.java           Parsed results per unchanged file
│   ├── reporter/
│   │   ├── DashboardReporter.java  Default summary view
│   │   ├── CliReporter.java        Detail, watch and score views
│   │   ├── HtmlReporter.java       HTML report
│   │   └── JsonReporter.java       JSON export
│   └── watch/
│       └── LogWatcher.java         Live monitoring
├── docs/
│   ├── INSTALL.md
│   ├── USAGE.md
│   ├── FEATURES.md
│   └── LOG_ACTIVATION.md
├── lib/                     Downloaded jars (created by build.sh)
└── out/                     Compiled classes (created by build.sh)
```

## Requirements

- **JDK 17+** (JDK 21 recommended)
- Git Bash on Windows (or any POSIX shell)
- PowerShell 5.1+ for the `.ps1` wrapper
- ~5 MB disk (jar + compiled classes)

No Maven/Gradle/Node/external tools.

## License

MIT.
