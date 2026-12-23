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
or opening a pull request.

Use prove-it-works. Verify against the real artifact, not a proxy, a
self-report, or "it compiles".

On a risky diff, run blast-radius and interrogate.

Keep each commit and pull request focused on a single logical change. Map
pull requests to issues one to one.

Iterate on a pull request branch with new commits on top. Never amend a
commit. Never force-push a pull request branch. Never rebase a pushed
branch. Take the base in only when the branch conflicts with it, and then
by merging the base.

Never merge a pull request as an agent. Stop when it is ready. A human
merges.

Nothing is pushed until the local review gate and the independent local
review have run.

## Pull requests

Fill in every section of `.github/pull_request_template.md`, in this order:

```
## Why

## What changed

## Scope

## Blast Radius

## Verification

## Review
```

Before opening a pull request, run blast-radius and then the Opening a PR
playbook to fill in the template. The repo skill for that sequence is
[`cwfgw4k-pr`](skills/cwfgw4k-pr/SKILL.md).

A pull request title starts with the ticket id, a colon, and a summary.

## Review steps

1. Run [`cwf-review`](skills/cwf-review/SKILL.md) on the branch
   diff before the first push. Recap the diff, review test coverage, and
   audit style against the MUST and SHOULD rules in the style guides.
2. Have the final diff reviewed by someone other than its writer, in a
   separate session or agent that did not write the code, before the first
   push and again after each batch of CI review fixes.
3. Put that independent review, what it found, and each declined finding
   with the reason in the Review section of the pull request body.
4. After CI posts an Automated PR review, fix each DEFECT and NEEDS
   JUSTIFICATION finding or decline it with a reason, reply on that thread,
   and resolve it. NITs are optional.

## Verification gate

`./gradlew check --rerun-tasks` is the canonical pre-PR verification gate.
The branch tip must pass it before the pull request is opened. Run the
tests for any scripts the change adds or touches.
