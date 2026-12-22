#!/bin/sh
# Print AGENTS.md into the session. A missing file must not fail session start.
cat >/dev/null 2>&1 || true

root="${CLAUDE_PROJECT_DIR:-}"
if [ -z "$root" ]; then
  root=$(git rev-parse --show-toplevel 2>/dev/null) || exit 0
fi

agents="$root/AGENTS.md"
[ -f "$agents" ] || exit 0
cat "$agents" || exit 0
exit 0
