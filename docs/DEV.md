# Local Development

## Prerequisites

- **JDK 25** — install it yourself where Gradle can detect it (`JAVA_HOME` or a standard install location); no toolchain resolver is configured, so nothing downloads one
- **Docker** — used by docker-compose for Postgres, and by Testcontainers during the test suite
- **Node** — *not* required directly; the `node-gradle` plugin downloads its own copy on first build

Everything else (Kotlin compiler, Vite, Postgres image) is fetched on demand.

## One-time setup

```sh
cp dev.properties.example dev.properties
echo "AUTH_SESSION_SECRET=$(openssl rand -hex 32)" >> dev.properties
```

`dev.properties` is gitignored. The Gradle `run` and `seed` tasks read it and inject each entry as an environment variable on the JVM, mirroring how Cloud Run injects config in production. Pick a stable session secret and leave it alone — regenerating it invalidates every logged-in session.

If you want a bootstrapped admin user on first boot (so you can log in to the UI), set `AUTH_ADMIN_USERNAME` and `AUTH_ADMIN_PASSWORD` in `dev.properties`. The seeder only fires when the users table is empty; once an admin exists, it ignores them. Set both or neither: the app refuses to boot with only one, even after an admin exists.

`.git-blame-ignore-revs` lists repo-wide reformats, which GitHub's blame view already skips. To skip them in local blame too:

```sh
git config blame.ignoreRevsFile .git-blame-ignore-revs
```

## Database

```sh
docker compose up -d postgres
```

Postgres 18 listens on `localhost:5432` with user/db/password all set to `cwfgw4k` (matches the defaults in `application.yaml`). Flyway migrations run automatically the first time the app boots against an empty database.

[`db/schema.sql`](../db/schema.sql) is the schema those migrations add up to: `pg_dump --schema-only`, run inside a throwaway Postgres the chain has migrated. It is generated, never edited; a correction goes in the next migration. After adding a migration, run `./gradlew updateSchemaDump` and commit the result. `check` runs `checkSchemaDump`, which fails when the two disagree.

## Populate seed data

```sh
./gradlew seed
```

Resets the docker-compose Postgres to a clean state and runs `SeedMain`, which creates a league plus the 2026 Spring (CSV) and 2026 Summer (TSV) seasons, pulls the real ESPN tournament calendar for each date range, imports the seed roster of full-name PGA players, and finalizes every tournament ESPN already reports as completed. Drops the named volume first, so this is destructive — only use it on the local docker-compose database.

## Run the backend

```sh
./gradlew run
```

Boots Ktor on `http://localhost:8080`. Serves the bundled React UI at `/` and the JSON API under `/api/v1/*`. The first run takes a minute (npm install + Vite build); subsequent runs are incremental.

## UI dev mode (hot reload)

In one terminal, run the backend as above. In another:

```sh
cd ui
npm run dev
```

Vite serves the UI at `http://localhost:5173` with hot module reload, proxying `/api/*` to the Ktor backend on `:8080`. Use this for any non-trivial UI work — the bundled-UI mode (`./gradlew run` only) is for verifying the production-shaped path before deploy.

## Verification

```sh
./gradlew check --rerun-tasks
```

Runs the full gate: backend tests + ktlint + detekt + Kover coverage verify + the schema-dump check (`checkSchemaDump`) + UI lint (`uiLint`) + the UI's Prettier check (`uiFormatCheck`; `cd ui && npm run format` fixes it) + UI unit tests. This is the canonical command — `./gradlew test` skips coverage and the UI tests, so don't trust it alone. `--rerun-tasks` is part of it: the build cache is on, and a cached or up-to-date `:test` verifies nothing. [`.claude/CLAUDE.md`](../.claude/CLAUDE.md) → Verification says how to read the result.

GitHub Actions runs the same gate on every pull request and on `main` after a merge (`.github/workflows/check.yml`). Gradle runs in the reusable workflow in `pcold/actions`, at its `main` branch, whose check is named `gradle / gradle check`. The scripts' own tests run in a job beside it. The job `gradle check`, the one that `main` requires, fails unless both passed, and then asserts from the Gradle job's log that `:test` and `:detekt` really ran. It reports the check without running Gradle for a pull request that changes only `.md` files, and for a push to `main` whose exact tree an earlier run passed the gate on, with that tree at its head. Editing a pull request's title or body starts no run, and the check its head already has stands. On a pull request the Gradle run also fails on any changed line that a coverage report lists as never run (the `diffCoverage` task). When the gate fails on a pull request, the job posts one comment (`.github/scripts/comment-gate-digest.sh`) naming the failed tasks, tests and errors and whether a re-run could fix them. Later runs rewrite that comment, and a green run marks it resolved. A fork's pull request gets the digest in the job summary only. After a local check, `.github/scripts/diff-coverage.sh origin/main ui/coverage/lcov.info build/reports/kover/report.xml detekt-rules/build/reports/kover/report.xml` runs the same check on your commits and your edits to tracked files (`git add -N` a new file first), measured from where it left `origin/main`.

`scripts/setup-branch-protection.sh` records the protection `main` is meant to carry and applies it.

`.github/workflows/secret-scan.yml` and `.github/workflows/dependency-review.yml` also run on every pull request. They are not required status checks. Secret scan fails when gitleaks finds a credential in git history reachable from the pull request. Dependency review fails when the diff introduces a dependency with a known vulnerability of moderate severity or higher.

`.github/workflows/claude-review.yml` runs the automated review through the reusable workflow in `pcold/actions`, at its `main` branch, on the Claude subscription in the `CLAUDE_CODE_OAUTH_TOKEN` secret. Its check is named `review / Claude review`. The job log names the model it chose, and the summary comment ends by naming who paid. The `@claude` job runs on one credential, and the optional repository variable `REVIEW_AUTH` says which: `sub` (the default) for `CLAUDE_CODE_OAUTH_TOKEN`, or `api` for `ANTHROPIC_API_KEY`. It fails before the agent starts if the variable has any other value, if the credential it names is missing, or if both are set, and it runs with the repo's Claude Code hooks off. The variable reaches both jobs, and the automated review fails on `api`, because the shared workflow's `api` path takes a federated identity that this workflow does not pass.

## Useful tasks

| Task | Description |
|------|-------------|
| `./gradlew run` | Run the backend locally, serving the bundled UI. |
| `./gradlew seed` | Reset Postgres and populate the 2026 Spring + Summer seasons end-to-end. |
| `./gradlew check --rerun-tasks` | Full verification gate (tests + lint + coverage + schema dump + UI lint + UI tests). |
| `./gradlew uiBuild` | Build the production UI bundle into `ui/dist/`. |
| `./gradlew uiTest` | Run UI unit tests with coverage. |
| `./gradlew buildFatJar` | Build the deployable fatJar (`build/libs/cwfgw4k-all.jar`). |
| `./gradlew generateJooq` | Regenerate jOOQ classes against a throwaway Postgres migrated by Flyway. |
| `./gradlew updateSchemaDump` | Regenerate the tracked `db/schema.sql` from the migrations. |

## Review feedback

When a review is submitted on a pull request, or a comment is left on its diff, [`.github/workflows/review-feedback-event.yml`](../.github/workflows/review-feedback-event.yml) records the event. That file requests no permissions and does not check out the pull request: on a fork, the merge commit's copy of the file is what runs. [`.github/workflows/review-feedback.yml`](../.github/workflows/review-feedback.yml) then runs from the default branch. It assigns the pull request author when GitHub allows an assignment, and comments to ask them to respond. The automated review's own findings are not routed, because it posts them with the workflow token, and GitHub starts no workflow from what that token does.

The author replies in each thread and resolves the thread once the point is fixed. If the pull request must not merge yet, the author marks it as a draft. A review that requests changes tells them it must not merge yet.

## Deploying

`.github/workflows/deploy.yml` ships `main` to Cloud Run. It starts when the `Check` workflow passes for a push to `main`. It builds the fat jar and the image, tags the image with the commit SHA, runs `gcloud run deploy`, and then calls `/api/v1/health` on the service URL, which serves the new revision unless traffic is pinned to another.

- **Approval.** The job runs in the `production` environment. While that environment has a required reviewer, each deploy waits in the Actions tab until it is approved or rejected.
- **By hand.** `gh workflow run deploy.yml` deploys the tip of `main`. Add `-f sha=<commit>` for an earlier commit; it must be on `main`.
- **Rolling back.** The quickest way is to route traffic to the previous revision: `gcloud run services update-traffic cwfgw4k --region us-west1 --to-revisions <revision>=100`. Traffic then stays pinned there, so run the same command with `--to-latest` once a fixed revision is out.
- **One-time setup.** `deploy/setup-github-deploy.sh` creates the service account and the Workload Identity Federation the workflow authenticates with, and prints the repository variables to set.

## Claude Code settings

`.claude/settings.json` is checked in, so a Claude Code session in a fresh clone behaves like one in any other. The deny list applies at once; the rest applies once the folder is trusted. It sets:

- **Permissions, allowed.** The git, gh, npm and npx subcommands the workflow uses; every `./gradlew` task; `sed -n` and `mkdir -p`; a handful of exact commands for checking on and stopping a locally run jar; read-only `gcloud run` and `gcloud logging` queries; `rtk`'s own reporting commands; the code-review graph's read-only tools; and the Linear tools for reading issues and saving issues, comments and projects. The path rules allow reading under `/tmp` and `/private/tmp` and editing under `/private/tmp/claude-501`, which holds each session's scratch directory. Grants under a home directory, such as the worktree root the `parallel-tickets` skill uses, differ per machine and live in the gitignored `.claude/settings.local.json`.
- **Permissions, denied.** Force-push (`--force` or `-f`, or a `+` refspec after the remote, since straight after `push` git reads it as the remote), `commit --amend`, `reset --hard` and `clean -fd`, each in any position after the verb and behind `git -C` or another git option; merging a PR through `gh pr merge` or `gh api`; npm's `--prefix` / `-C`, which would run another directory's scripts; `rtk proxy` (which would run any of those past the deny list); and reading the Gradle wrapper jar.
- **No rule for a bare command.** Plain `ls`, `cat`, `head`, `tail`, `wc`, `sort`, `grep`, `find` and `echo` are in Claude Code's built-in read-only set and run without a prompt. Write-capable forms (`find -exec`, a redirect outside the editable paths) and commands such as `cp`, `mv`, `tee` and `awk` are not pre-approved. A `Bash(<verb> *)` rule would pre-approve every spelling of the verb, including the ones a deny rule's text misses, so [`.claude/CLAUDE.md`](../.claude/CLAUDE.md) → Agent permissions forbids one. `./gradlew` is the one whole-tool rule, since no deny rule guards it.
- **Auto-compact at 200k tokens**, through `CLAUDE_CODE_AUTO_COMPACT_WINDOW`.
- **The status line**, drawn by `.claude/statusline.sh` (it needs `jq`): model and effort level, directory, branch, account, context used against the compact window, and rate-limit usage.
- **The code-review-graph MCP server**, enabled without a prompt; see the next section.
- **Hooks.** `.claude/hooks/block-destructive-git.py` refuses a Bash command that force-pushes, amends, hard-resets, cleans, deletes a remote branch, pushes to `main` or to a target it cannot read, writes a ref or branch protection through the API, or merges a PR. `format-ui.py` runs the checkout's Prettier over a file edited under `ui/`. `memory-sweep-due.sh` says at session start when the agent memory is due for the `memory-sweep` skill. `session-start-agents.sh` prints `AGENTS.md` at session start. The `Claude settings` workflow lints this file with `.github/scripts/check-claude-settings.sh`.

Personal overrides go in `.claude/settings.local.json`, which is gitignored. Every path rule under a home directory goes there too, wherever the clone lives.

## Code-review graph (for Claude Code sessions)

The repo is wired for [code-review-graph](https://pypi.org/project/code-review-graph/), a local knowledge graph of the code that Claude Code queries for callers, callees, tests and the impact of a change. It is optional: each of its hooks checks for the tool and does nothing when it is missing.

```sh
pipx install code-review-graph         # once per machine; the hooks call this binary
code-review-graph build                # once per clone; about two seconds
git config core.hooksPath .githooks    # once per clone
```

- `.mcp.json` starts the graph's MCP server for a Claude Code session through `uvx`, so [uv](https://docs.astral.sh/uv/) needs to be installed too. `.claude/settings.json` allows the server's read-only tools.
- The same settings file keeps the graph current: it runs an incremental update after each edit and prints the graph's status at session start. `.githooks/pre-commit` updates it before a commit.
- The graph lives in `.code-review-graph/`, which is gitignored. Delete the directory and rebuild if it ever looks wrong.
- `core.hooksPath` switches on every hook in `.githooks`, and `pre-push` is not one of the graph's: it refuses to push a branch other than `main` that is not named `<user>/cwf-<num>-<slug>`, the name Linear gives an issue, and it refuses to create a branch whose pull request already merged. When `gh` is missing, does not answer within a few seconds, or does not return a count, that second check warns and allows the push. `.github/workflows/branch-name-check.yml` checks the same name pattern on a pull request.
