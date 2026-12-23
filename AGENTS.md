# Agent working rules

These rules apply to every coding session in this repository. They load at
session start. A session does not wait for a slash command.

The style guide lives in [`.claude/CLAUDE.md`](.claude/CLAUDE.md). Backend
rules live in [`src/CLAUDE.md`](src/CLAUDE.md). Frontend rules live in
[`ui/CLAUDE.md`](ui/CLAUDE.md).

If the checkout has `.claude/poteto-mode.md`, read it before any other work.
If it has `.claude/skills/cwfgw4k-pr/SKILL.md`, open the pull request with
that skill.

`/poteto-mode` is the slash-command form of these same rules. It takes
effect only as the very first text of a prompt. A line like "Run
/poteto-mode. You are..." is just text and does nothing. These written
rules still apply when nobody types that command.

## One session owns the ticket

One long Claude Code session takes one ticket all the way to a pull request
that is ready to merge. Its brief is the ticket and "follow AGENTS.md". The
session does every step itself, in this order, without stopping for approval:

1. Write the code and its tests.
2. Run the [local reviews](#local-reviews).
3. Pass the [verification gate](#verification-gate).
4. Open the [pull request](#pull-requests).
5. Work through [CI and the automated review](#ci-and-the-automated-review).

The session is done when the Automated PR review verdict is CLEAN at the
current head and every check is green. It then reports and ends. If something
it cannot fix blocks it, it reports the blocker and ends. It never merges. A
human merges.

The exception is a run that the user starts with
[`parallel-tickets`](.claude/skills/parallel-tickets/SKILL.md). That skill
splits these steps between a coordinator and its agents.

### Starting a session

Start the session in the background and wait for it to end. Do not poll it,
narrate its progress, or add helpers that supervise it. Report only when it
ends or is stuck.

Run it on Opus, signed in with the Claude Code subscription login. Never set
`ANTHROPIC_API_KEY` and never use API billing.

## How to work

Match the task to a playbook: investigation, bug fix, feature, refactoring,
or opening a pull request. The playbooks, blast-radius, and interrogate come
from the pstack plugin. If the Skill tool refuses one, read its file in the
plugin and follow it.

Use prove-it-works. Verify against the real artifact, not a proxy, a
self-report, or "it compiles".

Keep each commit and pull request focused on a single logical change. Map
pull requests to issues one to one.

## Git

If the checkout is not already on the ticket's branch, create a worktree for
it with `bin/ticket-worktree`. It branches from the latest `origin/main` and
takes the branch name that Linear gives the issue.

Never push to `main`. Never amend a commit. After the first push, only add
commits: never rebase, and never force-push. Merge the base branch in only
when GitHub shows that the pull request conflicts with it.

## Local reviews

Nothing is pushed until these have run on the branch diff, in this order:

1. Delete every comment that restates the code. The cover-the-comment test in
   the style guide decides which ones do.
2. Run [`cwf-review`](.claude/skills/cwf-review/SKILL.md). It recaps the diff,
   reviews test coverage, and audits style against the MUST and SHOULD rules
   in the style guides.
3. If the diff is risky, run interrogate. Agents that did not write the change
   try to break it, and a finding counts only when a run reproduces it. A diff
   is risky when it touches a migration, auth, money, an API contract, or
   scoring.
4. Have a separate session or agent that did not write the code review the
   final diff with the prompt in `.github/workflows/claude-review.yml`. Give
   the reviewer `git diff <base>...HEAD`, not `gh pr diff`, which leaves out
   commits that are not pushed yet.

## Verification gate

The gate is `./gradlew check --rerun-tasks` and every
`.github/scripts/*.test.sh`, plus the tests of any other script the change
touches. The branch tip must pass all of it before each push.
**Verification** in the style guide says how to read the result. Step 5 of
[`resolve-reviews`](.claude/skills/resolve-reviews/SKILL.md) has the one
exception, for a prose fix made after the gate ran.

## Pull requests

Before opening a pull request, run blast-radius and then the Opening a PR
playbook to fill in the template. Blast-radius finds what the diff could break
outside itself, and proves by running code the one fact that makes the diff
safe. If it changes the diff, repeat the local reviews and the gate.

A pull request title starts with the ticket id, a colon, and a summary. The
body fills in every section of `.github/pull_request_template.md`, in this
order:

```markdown
## Why

## What changed

## Scope

## Blast Radius

## Verification

## Review
```

The Review section holds each independent review, what it found, and each
declined finding with the reason.

Never add the `size-exception` label. Only the repository owner may add it. If
the size check fails, split the change or report it.

## CI and the automated review

Repeat these steps until the session is done:

1. Wait with a command that blocks, such as `gh pr checks <number> --watch`.
   The review run removes the `re-review` label when it ends. While the label
   is on, the verdict you see is the old one.
2. Fix every red check, and every DEFECT and NEEDS JUSTIFICATION finding in
   the Automated PR review. If a finding is wrong, decline it with a reason
   instead. NITs are optional.
3. Repeat local review step 4 and the verification gate, then push the fixes
   as new commits.
4. Reply on the thread of each finding with the fix or the reason, then
   resolve the thread with the GraphQL mutation `resolveReviewThread`. Start
   the reply with `⛳ <user>:`, where `<user>` is the part of the branch name
   before the first slash.
5. Add the `re-review` label, because a push alone starts no review. Step 6 of
   `resolve-reviews` has the command.
