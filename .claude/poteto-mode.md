# Agent working rules

These rules apply to every coding session in this repository. Session start
prints `AGENTS.md`, which points here. A session does not wait for a slash
command.

The style guide lives in [`.claude/CLAUDE.md`](CLAUDE.md). Backend
rules live in [`src/CLAUDE.md`](../src/CLAUDE.md). Frontend rules live in
[`ui/CLAUDE.md`](../ui/CLAUDE.md).

`/poteto-mode` is the slash-command form of these same rules. It takes
effect only as the very first text of a prompt. A line like "Run
/poteto-mode. You are..." is just text and does nothing. These written
rules still apply when nobody types that command.

## How to work

Match the task to a playbook: investigation, bug fix, feature, refactoring,
or opening a pull request. The playbooks, blast-radius, and interrogate come
from the pstack plugin. If the Skill tool refuses one, read its file in the
plugin and follow it.

Use prove-it-works. Verify against the real artifact, not a proxy, a
self-report, or "it compiles".

Keep each commit and pull request focused on a single logical change. Map
pull requests to issues one to one.

[`AGENTS.md`](../AGENTS.md) says how one session carries a ticket through the
pull request, CI, and the automated review.

## Git

If the checkout is not already on the ticket's branch, get onto it:

- When the ticket has no branch yet, create a worktree for it with
  `bin/ticket-worktree`. It branches from the latest `origin/main` and takes
  the branch name that Linear gives the issue.
- When the branch already exists, do not use the script. It branches from
  `main`, so it either fails or leaves out the branch's commits. Find the
  branch's worktree with `git worktree list` and work there. If it has none,
  run `git fetch origin`, then `git worktree add ../cwf-<num> <branch>`. If the
  branch is pushed, run `git pull --ff-only` before you edit.

Never push to `main`. Never amend a commit. After the first push, only add
commits: never rebase, and never force-push. Merge the base branch in only
when GitHub shows that the pull request conflicts with it.

## Review steps

Before the first push, run these on the branch diff, in this order. A fix round
repeats only what step 5 of
[`resolve-reviews`](skills/resolve-reviews/SKILL.md) names.

1. Delete every comment that restates the code. The cover-the-comment test in
   the style guide decides which ones do.
2. Run [`cwf-review`](skills/cwf-review/SKILL.md). It recaps the diff, reviews
   test coverage, and audits style against the MUST and SHOULD rules in the
   style guides.
3. If the diff is risky, run interrogate. Agents that did not write the change
   try to break it, and a finding counts only when a run reproduces it. A diff
   is risky when it touches a migration, auth, money, an API contract, scoring,
   or anything else on the Tier 2 list in
   [`review-contract.md`](review-contract.md).
4. Have a separate session or agent that did not write the code review the
   final diff against [`review-contract.md`](review-contract.md), which the CI
   review also applies. Give the reviewer `git diff <base>...HEAD`, not
   `gh pr diff`, which leaves out commits that are not pushed yet.

Put each independent review, what it found, and each declined finding with the
reason in the Review section of the pull request body.

## Verification gate

The gate is `./gradlew check --rerun-tasks` and every
`.github/scripts/*.test.sh`, plus the tests of any other script the change
touches. The branch tip must pass all of it before each push.
**Verification** in the style guide says how to read the result. Step 5 of
`resolve-reviews` has the one exception, for a prose fix made after the gate
ran.
