# Agent instructions

The style guide and the agent kickoff live in [`.claude/CLAUDE.md`](.claude/CLAUDE.md).
The kickoff below is the same text.

## Agent kickoff

Start every coding session with `/poteto-mode` as the very first text of the
prompt. `/poteto-mode` only takes effect when it is the very first text of a
prompt. A line like "Run /poteto-mode. You are..." is just text and does
nothing.

Use prove-it-works. On a risky diff, run blast-radius and interrogate.

Fill in every section of `.github/pull_request_template.md`. Before opening a
pull request, run blast-radius and then the Opening a PR playbook to fill in
the template.
