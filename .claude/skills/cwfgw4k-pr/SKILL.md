---
name: cwfgw4k-pr
description: Open a cwfgw4k pull request. Walks through blast-radius, then the Opening a PR playbook, and fills Why, What changed, Scope, Blast Radius, Verification, and Review from .github/pull_request_template.md.
---

# cwfgw4k-pr

Open a pull request for this repository. The body fills every section of
[`.github/pull_request_template.md`](../../../.github/pull_request_template.md).
The working rules live in [`.claude/poteto-mode.md`](../../poteto-mode.md).

## When to invoke

- The user asks to open a pull request, or a playbook reaches Opening a PR.
- The branch tip is ready for review and no pull request exists yet.

This skill is not for iterating on an open pull request. Use
[`resolve-reviews`](../resolve-reviews/SKILL.md) for that.

## Procedure

Run the steps in order. Do not open the pull request until blast-radius and
the Opening a PR playbook have both run, and until
[`cwf-review`](../cwf-review/SKILL.md) and the independent local review have
run on the final diff.

### 1. Confirm the branch and the ticket

Read the current branch, the ticket id in that branch name, and
`.github/pull_request_template.md`. The title is `CWF-<n>: <summary>`. The
body names that ticket and no other.

### 2. Run blast-radius

Run the blast-radius skill on the branch diff against the pull request base.
Find the one fact the change is safe because of, and prove it by running
code. Keep the writeup. The `## Blast Radius` section of the body comes from
that writeup.

### 3. Run the Opening a PR playbook

Follow the Opening a PR playbook. Use step 4 for its body, and step 5 for
its push and open. Do not open the pull request during this step. Apply the
repo differences in [`.claude/CLAUDE.md`](../../CLAUDE.md) under
**Differences from pstack**:

- The title is `CWF-<n>: <summary>`.
- The body fills every section of the pull request template, including
  `## Review`.
- Nothing is pushed until `cwf-review` and the independent local review have
  run.
- A pushed branch is never rebased or force-pushed.
- An agent never merges the pull request.

### 4. Fill the six sections

Write the body with these headings, in this order, matching the template
exactly. Each section holds real text. The template placeholder does not
count.

```
## Why

Why this change exists. Open with the ticket goal.

## What changed

What landed in the diff. Name the files and the behavior that changed.

## Scope

What is in this change, and what is out.

## Blast Radius

What this change could break outside the diff. Use the blast-radius writeup
from step 2. Name the safety fact and the proof.

## Verification

What was run, and what the result was. Include `./gradlew check --rerun-tasks`
and the tests for any scripts the change adds or touches.

## Review

The independent local review: reviewer, model, the head it reviewed, and
whether it ran before the first push or after which batch of CI review
fixes. Then what it found, with each declined finding and the reason.
```

### 5. Open the pull request

Push the branch, then open the pull request ready for review. Do not merge
it. A human merges.
