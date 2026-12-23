# Session start

Session start prints this file. A session does not wait for a slash command.

The working rules live in [`.claude/poteto-mode.md`](.claude/poteto-mode.md).
Read that file.

The style guide lives in [`.claude/CLAUDE.md`](.claude/CLAUDE.md). Backend
rules live in [`src/CLAUDE.md`](src/CLAUDE.md). Frontend rules live in
[`ui/CLAUDE.md`](ui/CLAUDE.md).

Open a pull request with
[`.claude/skills/cwfgw4k-pr/SKILL.md`](.claude/skills/cwfgw4k-pr/SKILL.md).

## Pull requests

Fill in every section of `.github/pull_request_template.md`, in this order:

## Why

## What changed

## Scope

## Blast Radius

## Verification

## Review

Before opening a pull request, run blast-radius and then the Opening a PR
playbook to fill in the template.

A pull request title starts with the ticket id, a colon, and a summary.

## Local workers

The local worker is the process that starts one Claude Code session per
ticket. That session is the long coding session. It is not the worker.

The long coding session runs the code, the tests, the pull request, CI,
and the review fixes until the Automated PR review is CLEAN. After a push
that follows review fixes, that session adds the `re-review` label,
because a push starts no new review.

The local worker only starts that session. It reports when that session
ends.

Review comments that arrive after CLEAN start a new session.
