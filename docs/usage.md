# Usage Guide

## Quick Start

```bash
# 1. Enable verbose log in your IDE (do this once) — see docs/LOG_ACTIVATION.md
#    Covers VSCode, IntelliJ, Cursor, and Windsurf.

# 2. Use Copilot for a while (inline suggestions, chat completions)

# 3. Run the report
copilot-lens                      # Git Bash (after ./install.sh)
./copilot-lens.sh                 # Git Bash (from project dir)
.\copilot-lens.ps1                # PowerShell
```

By default, only console output is produced. No files are written to your current directory unless you explicitly use `report` or `export json`.

## Shell Wrappers

| Wrapper | Use it from | Invocation |
|---------|-------------|------------|
| `copilot-lens` | Git Bash / any POSIX shell (after `./install.sh`) | `copilot-lens <args>` |
| `./copilot-lens.sh` | Git Bash (project directory) | `./copilot-lens.sh <args>` |
| `.\copilot-lens.ps1` | PowerShell 5.1+ | `.\copilot-lens.ps1 <args>` |
| `copilot-lens.cmd` | cmd / PowerShell (repo folder on `PATH`) | `copilot-lens <args>` |

All of them accept the same arguments.

## Commands

### `copilot-lens` (default)

Short summary: all-time totals, the last 7 days, token usage per model and the Effectiveness Score breakdown. Console output only.

```bash
copilot-lens                                # auto-detect IDE
copilot-lens --days=30                      # longer recent window (max 90)
copilot-lens --full                         # add the detailed report
copilot-lens --ide=idea                     # force IntelliJ
copilot-lens --ide=vscode                   # force VSCode
copilot-lens --log=/path/to/custom.log      # manual log file
```

### `copilot-lens gain`

Daily request history; matches RTK's `gain` naming.

### `copilot-lens gain --history`

Daily trend of requests over time. Useful for weekly/monthly review.

### `copilot-lens discover`

Finds optimization opportunities:
- Largest single request (and what to do about it)
- Most-active workspace (folder name, VS Code)
- Low signal/noise (latency proxy: heavy input, short round-trip)
- Bloated summary ratio (chat-session data)
- Workspace repetition (chat-session data)
- Prompt repetition fingerprint (chat-session data)
- Your peak usage hours

### `copilot-lens snapshot`

Persists today's totals to `~/.copilot-lens/snapshots/YYYY-MM-DD.json`. Run this once a day (or after a coding session) to build a historical baseline.

```
$ copilot-lens snapshot
+================================================================+
|   GitHub Copilot Lens                                          |
|   Token & Premium Usage Analyzer                               |
+================================================================+

Snapshot saved
----------------------------------------------------------------
  Date              2026-08-24
  IDE               vscode
  Requests          47
  Input tokens      18,432
  Output tokens     6,891
  Total tokens      25,323

  File: C:\Users\you\.copilot-lens\snapshots\2026-08-24.json
```

### `copilot-lens trend`

Reads stored snapshots and renders an ASCII bar chart. Default is daily for the last 30 buckets.

```
$ copilot-lens trend --period=weekly --days=12
```

Options:
- `--period=daily|weekly|monthly` — bucket size (default: daily)
- `--days=N` — how many recent buckets to show (default: 30)

### `copilot-lens watch`

Live monitoring. Polls log file every 500 ms. Refreshes dashboard as new requests come in. `Ctrl+C` to exit.

### `copilot-lens export json`

Writes raw data to `copilot-lens-export.json` in the current directory. Combine with `jq`:

```bash
copilot-lens export json
cat copilot-lens-export.json | jq '.summary.requestCount'
cat copilot-lens-export.json | jq '.requests[] | select(.inputTokens > 1000)'
```

### `copilot-lens report`

Writes HTML report to `copilot-lens-report.html` in the current directory. Self-contained, dark mode auto-detected. Every chart has a legend; hover a bar for the exact value. Includes:
- Summary cards (requests, tokens, daily average, recent days, premium requests, estimated cost, score)
- Daily tokens by model and by source, daily requests by source (weekly beyond 120 days)
- Donuts and a table for models and sources
- Last N days (`--days=N`)
- Effectiveness Score breakdown
- Estimated API cost per month
- Requests by hour of day
- 10 largest requests

It is built from the logs, so no snapshots are needed.

### `copilot-lens score`

Prints the 0–100 Effectiveness Score with all 5 categories and improvement tips. Useful as a daily check without the full HTML report. Mirrors the score card in the HTML report. The calculation is described in the [README](../README.md#effectiveness-score).

### `copilot-lens mcp` (Windows only for invocation counts)

Lists configured MCP servers (including `~/.copilot/mcp-config.json` and `~/.allx/config.json`) and how many times each was called in Copilot CLI, VS Code chat and allx sessions. Helps identify MCP servers you configured but never use.

### `copilot-lens search "<query>"` (Windows only for full coverage)

Substring search across prompt text, response text, and session summaries. Returns up to `--limit` matches (default 20) with ±60-character snippets. Highlighted in the terminal.

```bash
copilot-lens search "authentication" --limit=5
```

### `copilot-lens export sft` (Windows only)

Exports chat sessions as OpenAI chat-format JSONL, ready for fine-tuning. One document per turn. Truncates to 8k tokens per document.

```bash
copilot-lens export sft --out=demo.jsonl
head -1 demo.jsonl | python3 -m json.tool
```

### `copilot-lens cost`

Estimates what your Copilot usage would cost at raw provider-API rates. Disclaimer: GitHub Copilot itself bills on premium requests, not tokens — these numbers are an upper bound.

```bash
copilot-lens cost --period=daily   # default
copilot-lens cost --period=weekly
copilot-lens cost --period=monthly
```

Prices are vendor list prices (input, output, cached input) built into `CostEstimator`; long-context surcharges are ignored. Models without a price, such as the local `allianz-coder`, count as $0 and are listed under the table.

Override pricing via config:
```properties
cost.input.gpt-4o=2.50
cost.output.gpt-4o=10.00
cost.cached.gpt-4o=1.25
```

### `copilot-lens init`

Writes default `./config.properties` in the current directory. Idempotent — does nothing if file exists. Use this to bootstrap a project for the first time; commit the resulting file so teammates inherit it.

### `copilot-lens install`

Copies the wrapper to `~/.local/bin/copilot-lens` so `copilot-lens` is runnable from anywhere. Adds the directory to PATH in `~/.bashrc` if missing. Idempotent.

Equivalent to the old `./install.sh`, but goes through the standard wrapper so output stays in the current terminal.

## Options

| Flag | Default | Description |
|------|---------|-------------|
| `--ide=vscode\|idea\|cursor\|windsurf\|cli\|auto` | `auto` | Data source (auto = latest IDE log plus CLI and VS Code chat sessions) |
| `--log=<path>` | (auto) | Manual log file path |
| `--period=daily\|weekly\|monthly` | `daily` | Trend grouping (used by `trend`) |
| `--days=N` | `7` summary, `30` trend | Recent window of the summary (max 90) / trend buckets |
| `--full` | off | Detailed report after the summary |
| `--no-ansi` | off | Disable colored output |
| `--help`, `-h` | off | Show help |

## Configuration

Edit `./config.properties` in the project root:

```properties
# IDE log globs (default values shown)
log.vscode=${APPDATA}/Code/logs/**/output_logging*.log
log.idea=${LOCALAPPDATA}/JetBrains/**/log/idea.log

# Cache
state.dir=${HOME}/.copilot-lens
cache.enabled=true

# Copilot CLI and VS Code chat sessions
cli.enabled=true
chatsession.enabled=true

# allx CLI (~/.allx); allx.home overrides the folder
allx.enabled=true
```

Lookup order (highest priority first):
1. `COPILOT_LENS_*` environment variables
2. `./config.properties` (project root)
3. `~/.copilot-lens/config.properties` (user-level)
4. Hard-coded defaults

> **Note:** environment variable override requires shell env-var support. If your environment blocks setting env vars, edit `config.properties` directly — it serves the same purpose.

## Parse Cache

Parsed log and chat session files are cached in `~/.copilot-lens/cache.json`; a file is parsed again only when its size or modification time changes. Disable with `cache.enabled=false` in `config.properties`.

## Enabling Verbose Logs

Copilot's verbose log is **OFF by default** in every supported IDE. Without enabling it, copilot-lens will print `Log file not found` even though the IDE is running — the log files simply do not exist yet.

Full step-by-step instructions for VSCode, IntelliJ, Cursor, and Windsurf (menu paths, verification commands, how to disable):

→ See [LOG_ACTIVATION.md](LOG_ACTIVATION.md)

## Output Interpretation

### Console Dashboard

```
  ALL TIME  2026-10-01 to 2026-12-28, active on 63 of 89 days
  ────────────────────────────────────────────────────────────────────────
  Requests          1,240
  Total tokens      8.4M  (input 8.1M + output 310.2K)
  Per active day    133.3K tokens, 19 requests
  Premium requests  42 (Copilot CLI)
```

- **Requests** = model calls; this is not the premium request count. **Premium requests** is what Copilot CLI reports.
- **Tokens** come from Copilot's own usage data where available, otherwise from a BPE count of the logged request body. See the data sources table in the [README](../README.md#data-sources).
- **Active on N of M days** = days with activity out of the calendar span.
- **SOURCES** splits the totals into VS Code, Copilot CLI and allx.

### HTML Report

`copilot-lens report` → `copilot-lens-report.html` → open in any browser. Dark mode auto-detected.

### JSON Export

`copilot-lens export json` → `copilot-lens-export.json` → pipe to `jq` or any JSON tool.

### Discover Findings

Severity-ranked list of optimization opportunities. Highest-severity first.

## Common Workflows

### Daily Tracking

```bash
# End of each coding session
copilot-lens snapshot

# Spot-check the trend
copilot-lens trend --period=daily --days=14
```

### Weekly Review

```bash
copilot-lens gain --history
copilot-lens trend --period=weekly --days=8
```

### Audit Before Refactor

```bash
copilot-lens discover
```

Address findings, then re-run later to compare.

### CI / Git Hook

```bash
copilot-lens --no-ansi > /dev/null
# Fails if log not found or other error
```

Combine with `export json` for trend tracking.

## Complementary: RTK Token Saver

If you also drive AI assistants (Claude Code, etc.) while working with copilot-lens, **RTK** can dramatically cut the token cost of their shell commands. Some corporate policies block rtk from running on Windows machines — in that case copilot-lens remains your fallback for *local IDE log analysis*, while RTK handles *AI-side* token savings.

**Quick start (Windows):**

1. Download the latest rtk Windows binary:
   https://github.com/rtk-ai/rtk/releases/download/v0.45.0/rtk-x86_64-pc-windows-msvc.zip
2. Extract somewhere on `PATH` (e.g. `~/.local/bin`).
3. Use `env-record.ps1` to persist the registry entry that the proxy relies on with rtk.exe path:
   ```bash
   env-record.ps1
   ```
4. Initialize AI skill savings:
   ```bash
   rtk init -g --copilot
   ```

From this point on, common shell commands (`git status`, `npm test`, `cat *.log`, `grep` etc.) routed through `rtk` return the same information in a fraction of the tokens.

**Why this is suggested alongside copilot-lens:** copilot-lens reduces *your IDE's* token spend (Copilot Chat calls); RTK reduces *your AI assistant's* token spend (shell commands the assistant runs). Together they cover both sides of the cost.

For full setup details, troubleshooting, and supported commands see:
https://github.com/rtk-ai/rtk/blob/develop/README.md

> **Note:** If your organization's endpoint security policy prevents rtk from running on Windows, copilot-lens continues to work fully on its own. RTK is purely complementary.
