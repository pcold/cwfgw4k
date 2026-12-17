#!/bin/sh
# SessionStart nag: one line when the auto-memory sweep is due, silence otherwise.
# Never fails the session, so every path exits 0. MEMORY_DIR overrides the location for testing.
cat >/dev/null 2>&1 || true

max_age_days=30
max_entries=40

repo_root=$(git rev-parse --show-toplevel 2>/dev/null) || exit 0
# A worktree's memory lives under the main clone's path, not the worktree's.
common_dir=$(cd "$repo_root" && cd "$(git rev-parse --git-common-dir)" 2>/dev/null && pwd -P) || exit 0
main_root=$(dirname "$common_dir")
memory_dir=${MEMORY_DIR:-"$HOME/.claude/projects/$(printf '%s' "$main_root" | sed 's/[^A-Za-z0-9]/-/g')/memory"}
[ -f "$memory_dir/MEMORY.md" ] || exit 0

# grep -c prints 0 and exits 1 on no match, so a `|| echo 0` fallback would print a second 0.
entries=$(grep -c '^- ' "$memory_dir/MEMORY.md" 2>/dev/null)
entries=${entries:-0}
stamp="$memory_dir/.last-sweep"
if [ -f "$stamp" ]; then
  mtime=$(stat -c %Y "$stamp" 2>/dev/null || stat -f %m "$stamp" 2>/dev/null || echo 0)  # GNU, then BSD
  age_days=$(( ( $(date +%s) - mtime ) / 86400 ))
  last="$age_days days ago"
else
  age_days=$max_age_days
  last=never
fi

if [ "$age_days" -ge "$max_age_days" ] || [ "$entries" -gt "$max_entries" ]; then
  echo "Memory sweep due: $entries entries in $memory_dir/MEMORY.md, last sweep $last. Run the memory-sweep skill."
fi
exit 0
