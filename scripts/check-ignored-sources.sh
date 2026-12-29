#!/usr/bin/env bash
# Fails if .gitignore would hide source files.
#  1. CI-safe: for every directory that contains tracked files, a NEW file placed there must not be ignored.
#  2. Locally: no existing file outside build output may be ignored (catches files that never reached git).
# Background: an unanchored "out/" once hid every hexagonal adapter/out/ package from git (see PLAN.md §16.2).
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

hidden=$(git ls-files | xargs -n1 dirname | sort -u \
  | sed 's|$|/RideDispatchProbe.java|' | git check-ignore --no-index --stdin || true)
if [[ -n "$hidden" ]]; then
  echo "ERROR: .gitignore would ignore new source files in these directories:" >&2
  echo "$hidden" | sed 's|/RideDispatchProbe.java$||' >&2
  exit 1
fi

ignored=$(git ls-files --others --ignored --exclude-standard \
  | grep -vE '(^|/)(build|\.gradle|\.kotlin|\.idea|out|bin|__pycache__)/|\.jqwik-database$|(^|/)\.env' || true)
if [[ -n "$ignored" ]]; then
  echo "ERROR: these files exist but are ignored by git (they would never be committed):" >&2
  echo "$ignored" >&2
  exit 1
fi
echo "OK: no source files are git-ignored"
