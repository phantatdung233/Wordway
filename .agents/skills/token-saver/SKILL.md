---
name: token-saver
description: >-
  Reduce token and context-window consumption on Wordway across code exploration,
  shell logs, verification runs, and replies using code-review-graph and context-mode MCP tools.
  Use when editing large Kotlin/Swift/TS/Python files, running Gradle/check.sh builds, debugging
  long logs, or working across multi-step implementation waves.
---

# Wordway Token-Saver Workflow

## 1. Explore via Graph Before Reading Files
- Query **`code-review-graph` MCP** first on Wordway's indexed graph (10,500+ nodes across Kotlin, Swift, TS, Python):
  - Symbols & snippets: `semantic_search_nodes_tool(include_source=True, expand_neighbors=True)`
  - Callers / dependents / tests: `query_graph_tool` (`callers_of`, `callees_of`, `tests_for`) and `get_impact_radius_tool`
  - Branch / diff review: `detect_changes_tool` and `get_review_context_tool`
- Read files only by exact line range (`StartLine`..`EndLine`) verified from graph results or `rg -n`. Never read entire 1,000+ line UI files (`AskScreen.kt`, `MomentsScreen.kt`, `PacksAndSettingsScreen.kt`).
- Verify exact target lines in source right before `edit_file`.

## 2. Keep Logs Out of Context (`context-mode` MCP)
- Run noisy commands (Gradle builds/tests, `./scripts/check.sh`, `pytest`, `vitest`, `adb` dumps, logcat) via **`context-mode` MCP** (`ctx_execute`, `ctx_search`) whenever available so large stdout/stderr stays in local SQLite FTS5 (`~/.context-mode`).
- When calling `run_command` directly, pass quiet/targeted flags (`--console=plain -q`, `pytest -q`) or pipe long inspection output through `tail`/`rg` keeping only actionable errors and stacktraces.

## 3. Fast Verification Loop
- Iterate with targeted module checks while coding:
  - Android: `cd mobile && ./gradlew :androidApp:ktlintFormat :androidApp:compileDebugKotlin --console=plain -q`
  - KMP shared tests: `cd mobile && ./gradlew :shared:jvmTest --console=plain -q`
  - Python inference: `cd inference && .venv/bin/pytest -q tests/<file>.py`
- Run full `./scripts/check.sh` once before finishing or committing.

## 4. Turn & Context Discipline
- Batch independent searches, reads, and edits in parallel tool calls.
- Answer concisely in Vietnamese without pasting large unmodified code blocks.
- Pair with `handoff`, `/compact`, and `.agents/rules/general.md` #24 (`<150k tokens` / 40% rotation) for long multi-wave sessions.
