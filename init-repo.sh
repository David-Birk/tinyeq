#!/usr/bin/env bash
# Legt das Git-Repo an und macht den ersten Commit. Einmal ausführen, danach löschen.
set -euo pipefail
cd "$(dirname "$0")"

if [[ -d .git ]]; then
  echo "Hier gibt es schon ein Git-Repo." >&2
  exit 1
fi

rm -f "$0"
chmod +x m0/eq.sh
git init -b main
git add -A
git commit -m "TinyEQ: Plan, M0-Setup, Rust-Daemon (DSP, CLI, WebSocket) und Android-App"
git log --stat --oneline
