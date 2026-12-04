#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

echo "==> [1/3] KMP shared JVM + cross-stack contract tests (Gradle Wrapper)"
if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
  for candidate in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "/usr/local/lib/android/sdk"; do
    if [[ -d "$candidate" ]]; then
      export ANDROID_HOME="$candidate"
      break
    fi
  done
fi

GRADLE_ARGS=(":shared:jvmTest" "--rerun")
if [[ "${CI:-}" == "true" ]]; then
  GRADLE_ARGS+=("--no-daemon")
fi
(cd "$ROOT_DIR/mobile" && ./gradlew "${GRADLE_ARGS[@]}")

echo "==> [2/3] TypeScript server workspace + contracts/OpenAPI validation (lint, typecheck, tests)"
pnpm --dir "$ROOT_DIR/server" install --frozen-lockfile
pnpm --dir "$ROOT_DIR/server" run check

echo "==> [3/3] Python inference worker + contracts/OpenAPI validation (lint, unit tests)"
VENV_DIR="$ROOT_DIR/inference/.venv"
STAMP_FILE="$VENV_DIR/.pyproject.sha256"
PYPROJECT_HASH="$(python3 -c 'import hashlib, pathlib, sys; print(hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest())' "$ROOT_DIR/inference/pyproject.toml")"

if [[ ! -x "$VENV_DIR/bin/pytest" || ! -x "$VENV_DIR/bin/ruff" || ! -f "$STAMP_FILE" || "$(cat "$STAMP_FILE")" != "$PYPROJECT_HASH" ]]; then
  if [[ ! -d "$VENV_DIR" ]]; then
    python3 -m venv "$VENV_DIR"
  fi
  "$VENV_DIR/bin/pip" install --quiet -e "$ROOT_DIR/inference[dev]"
  printf '%s' "$PYPROJECT_HASH" > "$STAMP_FILE"
fi

(cd "$ROOT_DIR/inference" && "$VENV_DIR/bin/ruff" check . && "$VENV_DIR/bin/pytest" -v)

echo "==> All Wordway monorepo checks passed."
