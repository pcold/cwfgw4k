---
name: memory-sweep
description: Triage the agent auto-memory for this repo and promote what belongs in reviewed metadata. Run when the SessionStart nag says a sweep is due, or when asked to sweep memory.
---

# Memory sweep

Auto-memory lives on one machine and nobody reviews it. Move each rule that matters to where its reader
will find it.

## Where

The SessionStart nag names the memory directory when a sweep is due. `.claude/hooks/memory-sweep-due.sh`
shows how it finds that directory.

## Dispositions

Give each memory file one disposition; judge the file, not its index line.

- **Repo**: a check (lint, test, hook) when one can catch it; otherwise the file whose reader needs it.
- **User-global**: user preferences and machine facts go to `~/.claude/CLAUDE.md`, never the repo.
- **Linear**: open work or a decision record. Cite its Linear ticket, don't copy it.
- **Drop**: name the reason (stale, superseded, already in repo, history).

Grep the target and merge into an existing rule; check the claim against today's code.

A promoted rule is 1-3 lines: constraint and reason, names not line numbers. See the comment length
budget in `.claude/CLAUDE.md`.

## Procedure

1. Triage in the session scratchpad, one row per file; it is not a repo file.
2. Promote under one Linear issue and its one PR, gated like any other: [`cwf-review`](../cwf-review/SKILL.md)
   before its first push.
3. Delete no memory until its rule has merged.
4. After merge, delete promoted and dropped files and their `MEMORY.md` lines; Linear and user-global
   rows once their home holds them.
5. Stamp: `touch <memory dir>/.last-sweep`.

A row that survives two sweeps gets a home.
