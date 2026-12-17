package com.cwfgw

import com.cwfgw.testing.HookRun
import com.cwfgw.testing.SILENT_SUCCESS
import com.cwfgw.testing.hookCommand
import com.cwfgw.testing.preToolUse
import com.cwfgw.testing.runHook
import com.cwfgw.testing.withoutDeveloperGitConfig
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** Claude Code lets a command through when its hook times out, so a slow verdict is no verdict. */
private val HOSTILE_INPUT =
    mapOf(
        "many variables in arithmetic" to
            "echo $(( ${"\$alpha_total_seconds + ".repeat(40)}$(date +%s) )); git push --force",
        "deeply nested arithmetic" to "echo ${"$(( ".repeat(60)}1${" ) )".repeat(60)}; git push --force",
        "a long line" to "echo ${"a{b,\"c\"} 1 ".repeat(5_000)}; git push --force",
    )

private data class Rule(val refusal: String, val shapes: Map<String, List<String>>)

private const val OWN_BRANCH = "pcold/cwf-1-own"

private const val BRANCH_CUT_FROM_MAIN = "pcold/cwf-1-cut"

private fun lines(vararg script: String): String = script.joinToString("\n")

private val HEREDOC_COMMIT_MESSAGE =
    lines(
        "git commit -m \"$(cat <<'EOF'",
        "Don't `git push --force` (or \"git reset --hard\")",
        "EOF",
        ")\"",
    )

private val FORCE_PUSH =
    Rule(
        refusal = "Blocked: force-push.",
        shapes =
            mapOf(
                "every spelling of the flag" to
                    listOf(
                        "git push --force",
                        "git push -f",
                        "git push origin pcold/cwf-1-x --force",
                        "git push --force-with-lease",
                        "git push --force-with-lease=main:abc123 origin x",
                        "git push --force-if-includes origin x",
                        "git push --mirror",
                        "git push origin +pcold/cwf-1-x",
                        "git push origin +HEAD:pcold/cwf-1-x",
                        "git push -uf origin x",
                        "git push --forc origin x",
                        "git push -o ci.skip -f",
                        "git push -o -n -f",
                        "git push -n --no-dry-run --force origin pcold/cwf-1-x:pcold/cwf-1-x",
                    ),
                "global options before the subcommand" to
                    listOf(
                        "git -C ../main push --force",
                        "git -c push.default=current push --force",
                        "git --git-dir .git --work-tree . push --force",
                        "git --no-pager push --force",
                    ),
                "quoting that the shell removes" to
                    listOf(
                        "git push '--force'",
                        "\"git\" \"push\" \"--force\"",
                        "git push --fo''rce",
                        "git push --for\\ce",
                        "git push $'--\\x66orce'",
                        "git push $\"--force\"",
                        "git push \\\n  --force",
                    ),
                "another command around it" to
                    listOf(
                        "git status && git push --force",
                        "git status; git push --force",
                        "git status | git push --force",
                        "git status & git push --force",
                        "git status\ngit push --force",
                        "(git push --force)",
                        "{ git push --force; }",
                        "if true; then git push --force; fi",
                        "for ((i = 0; i < 3; i++)); do git push --force; done",
                        "case x in x) git push --force;; esac",
                        "publish() { git push --force; }; publish",
                        "! git push --force",
                        "echo done # it's fine\ngit push --force",
                        "echo $((1 << shift)); git push --force",
                        "echo $(( (\$a + 1) * $(git push --force) ))",
                    ),
                "a substitution" to
                    listOf(
                        "echo $(git push --force)",
                        "echo \"pushed: $(git push --force)\"",
                        "echo `git push --force`",
                        "echo \"\${pushed:-$(git push --force)}\"",
                        "diff <(git push --force) expected",
                        "git status > >(git push --force)",
                        lines("cat <<EOF", "$(git push --force)", "EOF"),
                    ),
                "a redirection beside the flag" to
                    listOf(
                        "git push 2>&1 --force",
                        "git push >log --force",
                        "git push &>log --force",
                        "git push >|log --force",
                        "git push 2>&- --force",
                        lines("git push <<EOF --force", "EOF"),
                    ),
                "a wrapper" to
                    listOf(
                        "rtk git push --force",
                        "sudo -u git git push --force",
                        "GIT_TRACE=1 git push --force",
                        "env GIT_TRACE=1 git push --force",
                        "timeout 30 git push --force",
                        "command git push --force",
                        "echo origin | xargs git push --force",
                        "find . -name .git -exec git push --force ;",
                        "find . -name .git -execdir env GIT_TRACE=1 git push --force ;",
                        "/usr/bin/git push --force",
                        "script -q /dev/null git push --force",
                        "arch -arm64 git push --force",
                        "\"$(which git)\" push --force",
                    ),
                "a nested shell" to
                    listOf(
                        "bash -c 'git push --force'",
                        "bash -lc 'git push --force'",
                        "bash -euo pipefail -c 'git push --force'",
                        "bash +e -c 'git push --force'",
                        "sh -c \"bash -c 'git push --force'\"",
                        "/bin/zsh -c 'git push --force'",
                        "eval \"git push\" --force",
                        "bash <<< 'git push --force'",
                        lines("bash <<'EOF'", "git push --force", "EOF"),
                        lines("bash <<-EOF", "\tgit push --force", "\tEOF"),
                    ),
                "a git subcommand that runs commands" to
                    listOf(
                        "git submodule foreach git push --force",
                        "git submodule --quiet foreach --recursive 'cd src && git push --force'",
                        "git bisect run git push --force",
                    ),
                "an alias" to
                    listOf(
                        "git ps --force",
                        "git shove",
                        "git publish --force",
                        "git -c alias.x='push --force' x",
                        "git -c alias.x='!git push --force' x",
                    ),
            ),
    )

private val REMOTE_DELETE =
    Rule(
        refusal = "Blocked: deleting a remote branch.",
        shapes =
            mapOf(
                "every spelling" to
                    listOf(
                        "git push origin --delete pcold/cwf-1-x",
                        "git push -d origin pcold/cwf-1-x",
                        "git push --dele origin pcold/cwf-1-x",
                        "git push origin :pcold/cwf-1-x",
                        "git push origin -- :pcold/cwf-1-x",
                        "git push --prune origin",
                    ),
                "through gh" to
                    listOf(
                        "gh pr close 12 --delete-branch",
                        "gh pr close -d 12 -c 'superseded'",
                        "gh api -X DELETE repos/acme/app/git/refs/heads/x",
                        "gh api --method=delete repos/acme/app/git/refs/heads/x",
                    ),
            ),
    )

private val REF_WRITE =
    Rule(
        refusal = "Blocked: writing a ref or branch protection through the API.",
        shapes =
            mapOf(
                "any method but GET" to
                    listOf(
                        "gh api -X PATCH repos/acme/app/git/refs/heads/x -f sha=abc -F force=true",
                        "gh api -XPATCH repos/acme/app/git/refs/heads/main -f sha=abc",
                        "gh api repos/acme/app/git/refs -f ref=refs/heads/x -f sha=abc",
                        "gh api -X POST repos/acme/app/branches/main/rename -f new_name=old",
                        "gh api repos/acme/app/branches/pcold/cwf-1-x/rename -f new_name=main",
                        "gh api -X DELETE repos/acme/app/branches/main/protection",
                        "gh api -X PUT repos/acme/app/branches/main/protection/enforce_admins",
                    ),
                "a GraphQL mutation" to
                    listOf(
                        "gh api graphql -f query='mutation { deleteBranchProtectionRule(" +
                            "input: {branchProtectionRuleId: \"BPR_x\"}) { clientMutationId } }'",
                        "gh api graphql -f query='mutation { updateRef(" +
                            "input: {refId: \"R\", oid: \"abc\", force: true}) { clientMutationId } }'",
                    ),
            ),
    )

private val PUSH_TO_MAIN =
    Rule(
        refusal = "Blocked: push to main.",
        shapes =
            mapOf(
                "main named as the destination" to
                    listOf(
                        "git push origin main",
                        "git push -u origin main",
                        "git push origin HEAD:main",
                        "git push origin HEAD:heads/main",
                        "git push origin HEAD:refs/heads/main",
                        "git push origin refs/heads/main",
                        "git push origin 'refs/heads/*:refs/heads/*'",
                        "git push origin pcold/cwf-1-x main",
                        "git push --all",
                        "git push --branches origin",
                    ),
                "main checked out" to
                    listOf(
                        "git -C ../main push origin HEAD",
                        "git -C ../main push origin @",
                        "git -C ../main push",
                        "GIT_DIR=../main/.git git push origin HEAD",
                        "env GIT_DIR=../main/.git git push origin HEAD",
                    ),
                "a branch whose upstream is main" to
                    listOf(
                        "git -C ../cut push",
                        "git -C ../cut push origin",
                        "git -C ../cut ps",
                        "git -C ../cut push -u origin $BRANCH_CUT_FROM_MAIN",
                        "git -C ../cut push origin refs/heads/$BRANCH_CUT_FROM_MAIN",
                    ),
            ),
    )

private val UNCLEAR_PUSH =
    Rule(
        refusal = "Blocked: push target unclear.",
        shapes =
            mapOf(
                "after the line switches branch" to
                    listOf(
                        "git checkout main && git merge feature && git push",
                        "git switch main && git pull && git push",
                        "git switch main && git push origin",
                        "git checkout main && git push origin HEAD",
                        "git checkout -b x origin/main && git push -u origin x",
                        "git checkout -b x origin/main && git commit -m x && git push",
                        "git checkout -b x && git push",
                        "git checkout -b x && git push origin y",
                        "git checkout -b x && git checkout main && git push origin HEAD",
                        "git checkout -b x && git -C ../main push origin HEAD",
                        "git checkout -b \"\$NAME\" && git push -u origin HEAD",
                        "gh pr checkout 12 && git push",
                        "git sw main && git push",
                    ),
                "after the line changes directory" to
                    listOf(
                        "cd ../main && git push",
                        "cd ../main && git push origin HEAD",
                        "cd ../cut && git push -u origin $BRANCH_CUT_FROM_MAIN",
                        "cd \"$(git rev-parse --show-toplevel)\" && git push",
                        "pushd ../main && git push",
                        "popd; git push",
                        "{ cd ../main; git push; }",
                        "if cd ../main; then git push; fi",
                        "(cd /tmp && ls); git push",
                        "bash -c 'cd ../main && git push'",
                        "git checkout -b x && cd ../main && git push origin HEAD",
                    ),
                "a name the shell fills in" to
                    listOf(
                        "git push origin $(git branch --show-current)",
                        "git push -u origin \"$(git rev-parse --abbrev-ref HEAD)\"",
                        "git push origin \"HEAD:$(git branch --show-current)\"",
                        "git push origin \"\$BRANCH\"",
                        "git push \"\$REMOTE\" x:x",
                        "git push origin {main,dev}",
                        "git -C \"$(git rev-parse --show-toplevel)\" push origin HEAD",
                        "git -C \"\$REPOSITORY\" push",
                        "git -C ~/app push",
                        "GIT_DIR=\"\$REPOSITORY\" git push origin HEAD",
                    ),
                "a push refspec or mirror set on the line" to
                    listOf(
                        "git -c remote.origin.mirror=true push origin",
                        "git -c 'remote.origin.push=+HEAD:refs/heads/pcold/cwf-1-x' push origin",
                        "git --config-env remote.origin.push=SPEC push",
                        "git -c Push.Default=matching push origin",
                    ),
            ),
    )

private val AMEND =
    Rule(
        refusal = "Blocked: commit --amend.",
        shapes =
            mapOf(
                "every spelling" to
                    listOf(
                        "git commit --amend",
                        "git commit --amend --no-edit",
                        "git commit --amen",
                        "git commit -a --amend -m 'reworded'",
                        "git amend --no-edit",
                        "git commit -SDEADBEEF --amend --no-edit",
                    ),
                "run by a rebase" to
                    listOf(
                        "git rebase -x 'git commit --amend --no-edit' HEAD~3",
                        "git rebase -ix 'git commit --amend --no-edit' HEAD~3",
                        "git rebase --exec 'make' --exec='git commit --amend' HEAD~3",
                    ),
                "a message that could hide it" to
                    listOf(
                        "git commit -m \";\" --amend",
                        "git commit -m '#' --amend",
                        "git commit -m '' --amend",
                        "git commit -m --amend --amend",
                        "$HEREDOC_COMMIT_MESSAGE --amend",
                    ),
            ),
    )

private val HARD_RESET =
    Rule(
        refusal = "Blocked: reset --hard.",
        shapes =
            mapOf(
                "every spelling" to
                    listOf(
                        "git reset --hard",
                        "git reset --hard origin/main",
                        "git reset HEAD~1 --hard",
                        "git reset --har",
                        "git fetch && git reset --hard @{u}",
                        "git submodule foreach git reset --hard",
                        "trap 'git reset --hard' EXIT",
                    ),
            ),
    )

private val CLEAN =
    Rule(
        refusal = "Blocked: git clean.",
        shapes =
            mapOf(
                "every spelling" to
                    listOf(
                        "git clean -fd",
                        "git clean -f -d -x",
                        "git clean --force",
                        "git clean -f -e -n",
                        "git clean -fe -n",
                        "git clean -n --no-dry-run -fdx",
                        "git clean --dry-run --no-dry -f",
                        "git submodule foreach --recursive git clean -fdx",
                    ),
            ),
    )

private val MERGE =
    Rule(
        refusal = "Blocked: merging a PR.",
        shapes =
            mapOf(
                "gh pr merge" to
                    listOf(
                        "gh pr merge 12",
                        "gh pr merge 12 --squash --admin",
                        "gh pr merge --auto 12",
                        "gh -R acme/app pr merge 12",
                        "gh pr --repo acme/app merge 12",
                        "git push -u origin a:a && gh pr merge",
                    ),
                "the API" to
                    listOf(
                        "gh api -X PUT repos/acme/app/pulls/12/merge",
                        "gh api --method PUT /repos/acme/app/pulls/12/merge?merge_method=squash",
                        "gh api -X PUT repos/acme/app/pulls/12/merge-async",
                        "gh api repos/acme/app/pulls/12/merge -f merge_method=squash",
                        "gh api -X PUT https://api.github.com/repos/acme/app/pulls/12/merge",
                        "gh api -X PUT \"repos/acme/app/pulls/\$NUMBER/merge\"",
                        "gh api repos/acme/app/merges -f base=main -f head=pcold/cwf-1-x",
                        "gh api graphql -f query='mutation { mergePullRequest(input: {}) { clientMutationId } }'",
                        "gh api graphql -f query='mutation { enablePullRequestAutoMerge(input: {}) { id } }'",
                        lines(
                            "gh api graphql -f query=\"$(cat <<'EOF'",
                            "mutation { mergePullRequest(input: {}) { clientMutationId } }",
                            "EOF",
                            ")\"",
                        ),
                        lines("gh api graphql --input - <<'EOF'", "{\"query\": \"{ mergePullRequest }\"}", "EOF"),
                        "echo '{\"query\": \"mutation { mergePullRequest }\"}' | gh api graphql --input -",
                    ),
            ),
    )

private val UNCLEAR_OPTION =
    Rule(
        refusal = "Blocked: a git option the shell would fill in.",
        shapes =
            mapOf(
                "a brace expansion or substitution" to
                    listOf("git push origin --{force,tags}", "git reset --{hard,quiet}", "git reset --$(echo hard)"),
            ),
    )

private val UNCLEAR_QUERY =
    Rule(
        refusal = "Blocked: a GraphQL body read from a pipe",
        shapes =
            mapOf(
                "a body the line does not show" to
                    listOf(
                        "cat body.json | gh api graphql --input -",
                        "cat merge.graphql | gh api graphql -F query=@-",
                        "gh api graphql -F query=@merge.graphql",
                        "gh api graphql --field=query=@merge.graphql",
                        "gh api graphql --input merge.json",
                        "gh api graphql --input=merge.json",
                    ),
            ),
    )

private val UNREADABLE =
    Rule(
        refusal =
            "Blocked: git or gh in a command this hook cannot parse. " +
                "Close its quotes, parentheses and heredocs, move any `case` out of parentheses, or split it.",
        shapes =
            mapOf(
                "a construct left open" to
                    listOf(
                        "git log 'unclosed",
                        "git log \"unclosed",
                        "git log $(echo unclosed",
                        "git log `echo unclosed",
                        "git log \${unclosed",
                        "(gh pr view",
                        lines("cat <<EOF", "git log"),
                    ),
                "parentheses that may be arithmetic or subshells" to listOf("((git push --force); true)"),
                "an alias that expands to itself" to listOf("git loop"),
                "a case statement inside parentheses" to
                    listOf(
                        "echo \"$(case x in x) git push --force;; esac)\"",
                        "(if true; then case x in x) git push --force;; esac; fi)",
                    ),
            ),
    )

private val RULES =
    listOf(
        FORCE_PUSH,
        REMOTE_DELETE,
        REF_WRITE,
        PUSH_TO_MAIN,
        UNCLEAR_PUSH,
        AMEND,
        HARD_RESET,
        CLEAN,
        MERGE,
        UNCLEAR_OPTION,
        UNCLEAR_QUERY,
        UNREADABLE,
    )

private val ALLOWED =
    mapOf(
        "everyday git" to
            listOf(
                "git status",
                "git add -A",
                "git add src/{main,test}/App.kt",
                "git show HEAD@{1} stash@{0}",
                "\"$(which git)\" status",
                "trap 'rm -f out.log' EXIT; git status",
                "git fetch",
                "git fetch --force",
                "git rebase origin/main",
                "git rebase -x './gradlew check' origin/main && git push",
                "git submodule foreach git status",
                "git submodule update --init",
                "git checkout -b pcold/cwf-1-merge-cleanup origin/main",
                "git log --grep=--force",
                "git s",
                "git",
            ),
        "commits" to
            listOf(
                "git commit -m \"force push later\"",
                "git commit -m '--amend'",
                "git commit -am '--amend'",
                "git commit --message --amend",
                "git commit --fixup HEAD",
                "git commit -S -m x",
                "git commit -m\"$(cat message.txt)\" --author=\"\$AUTHOR\"",
                "git commit -m \"$(echo case)\"",
                HEREDOC_COMMIT_MESSAGE,
            ),
        "pushes to a branch of its own" to
            listOf(
                "git push",
                "git push origin HEAD",
                "git push -u origin pcold/cwf-1-x:pcold/cwf-1-x",
                "git push origin force",
                "git push origin main-fix",
                "git push origin feature/main",
                "git push origin refs/heads/x",
                "git push origin main:pcold/cwf-1-x",
                "git push -o --force origin x",
                "git push --dry-run origin main",
                "git push -n origin main",
                "git push --no-dry-run -n --force origin main",
                "GIT_DIR=.git git push origin HEAD",
                "cd ../cut && git push -u origin $BRANCH_CUT_FROM_MAIN:$BRANCH_CUT_FROM_MAIN",
                "git checkout -b x origin/main && git push -u origin x:x",
                "git -C \"\$REPOSITORY\" push -u origin x:x",
                "git -C ../cut push -u origin HEAD",
            ),
        "resets and cleans that discard nothing" to
            listOf(
                "git reset --soft HEAD~1",
                "git reset HEAD~1",
                "git reset --keep HEAD~1",
                "git reset README.md",
                "git reset -- --hard",
                "git clean -n",
                "git clean -nd",
                "git clean --dry-run -d",
                "git clean --no-dry-run --dry-run -f",
                "git clean -h",
                "git clean --help",
            ),
        "gh short of a merge" to
            listOf(
                "gh pr view 12",
                "gh pr merge --help",
                "gh pr list --search merge",
                "gh pr create --title 'Explain mergePullRequest' --body 'gh pr merge is blocked'",
                "gh pr close 12 -c '-d'",
                "gh api repos/acme/app/pulls/12/merge",
                "gh api -X GET repos/acme/app/pulls/12/merge -f page=1",
                "gh api repos/acme/app/git/refs/heads/x",
                "gh api repos/acme/app/branches/main",
                "gh api repos/acme/app/branches/main/protection",
                "gh api graphql -f query='{ viewer { login } }'",
                "gh api graphql -f query='{ repository(owner: \"acme\", name: \"app\") " +
                    "{ branchProtectionRules(first: 5) { nodes { pattern } } } }'",
                lines("gh api graphql --input - <<'EOF'", "{\"query\": \"{ viewer { login } }\"}", "EOF"),
                lines("gh api graphql -F query=@- <<'EOF'", "{ viewer { login } }", "EOF"),
                "gh api graphql -f query=@literal",
                "gh api repos/acme/app/pulls/12/comments",
                "gh api repos/acme/app/pulls/12/comments -f body='PUT pulls/12/merge is blocked'",
            ),
        "arithmetic beside git" to
            listOf(
                "echo $(( $(date +%s) << 2 )); git status",
                "echo $(( (1 + \${#name}) << $((2 * 3)) )) && git status",
                "for ((i = 0; i < 3; i++)); do git status; done",
            ),
        "text that only mentions git" to
            listOf(
                "grep -- --force file",
                "find . -type d -name git -o -name clean",
                "echo \"git push --force\"",
                "echo ok # git push --force",
                lines("cat > notes.md <<'EOF'", "git push --force", "EOF"),
                lines("cat > notes.md <<EOF", "don't git push --force", "EOF"),
            ),
        "a command it cannot parse that names neither program" to listOf("echo \"unclosed"),
    )

private val ALLOWED_ON_MAIN =
    listOf(
        "git checkout -b x && git push -u origin HEAD",
        "git switch -c x && git commit -m x && git push -u origin HEAD",
        "git checkout -b x && git push -u origin x",
        "git -C ../main checkout -b x && git -C ../main push -u origin HEAD",
        "git push -u origin x:x",
    )

private const val MAKE_REPOSITORY = """
    set -e
    git init --quiet --initial-branch="${'$'}1" .
    git -c user.name=Spec -c user.email=spec@example.com commit --quiet --allow-empty --message base
    git remote add origin https://example.invalid/app.git
    git update-ref refs/remotes/origin/main HEAD
    git update-ref "refs/remotes/origin/${'$'}1" HEAD
    git config push.default upstream
    git config "branch.${'$'}1.remote" origin
    git config "branch.${'$'}1.merge" "refs/heads/${'$'}2"
    git config alias.s status
    git config alias.ps push
    git config alias.sw switch
    git config alias.amend 'commit --amend'
    git config alias.shove '!git push --force'
    git config alias.publish '!git push'
    git config alias.loop loop
"""

private fun makeRepository(directory: File, branch: String, upstream: String) {
    directory.mkdirs()
    val process =
        ProcessBuilder("sh", "-c", MAKE_REPOSITORY, "sh", branch, upstream)
            .directory(directory)
            .withoutDeveloperGitConfig()
            .inheritIO()
            .start()
    process.waitFor() shouldBe 0
}

private fun judge(command: String, cwd: File, environment: Map<String, String> = emptyMap()): HookRun =
    runHook(
        command = hookCommand("PreToolUse", "block-destructive-git.py"),
        payload = preToolUse(command, cwd),
        cwd = cwd,
        environment = environment,
    )

/** Quoted because Kotest silently skips a test whose name opens with `!`. */
private fun testName(command: String): String = "`${command.replace("\n", "⏎")}`"

class BlockDestructiveGitHookSpec : FunSpec({
    val repositories = tempdir()
    val cwd = repositories.resolve("own")

    beforeSpec {
        makeRepository(cwd, branch = OWN_BRANCH, upstream = OWN_BRANCH)
        makeRepository(repositories.resolve("cut"), branch = BRANCH_CUT_FROM_MAIN, upstream = "main")
        makeRepository(repositories.resolve("main"), branch = "main", upstream = "main")
    }

    RULES.forEach { rule ->
        context(rule.refusal) {
            rule.shapes.forEach { (shape, commands) ->
                context(shape) {
                    withData(nameFn = ::testName, commands) { command ->
                        val run = judge(command, cwd)

                        run.exitCode shouldBe 2
                        run.stdout shouldBe ""
                        run.stderr shouldStartWith rule.refusal
                        run.stderr.trimEnd().lines() shouldHaveSize 1
                    }
                }
            }
        }
    }

    context("Allowed in silence") {
        ALLOWED.forEach { (shape, commands) ->
            context(shape) {
                withData(nameFn = ::testName, commands) { command ->
                    judge(command, cwd) shouldBe SILENT_SUCCESS
                }
            }
        }
    }

    context("On a checkout of main") {
        val main = repositories.resolve("main")

        withData(nameFn = { command -> "allowed: ${testName(command)}" }, ALLOWED_ON_MAIN) { command ->
            judge(command, main) shouldBe SILENT_SUCCESS
        }

        withData(
            nameFn = { command -> "blocked: ${testName(command)}" },
            "git push",
            "git push origin HEAD",
            "git checkout -b main && git push origin HEAD",
        ) { command ->
            judge(command, main).stderr shouldStartWith PUSH_TO_MAIN.refusal
        }
    }

    context("Blocked within seconds") {
        withData(HOSTILE_INPUT) { command ->
            val (run, duration) = measureTimedValue { judge(command, cwd) }

            run.exitCode shouldBe 2
            duration shouldBeLessThan 3.seconds
        }

        test("a line whose nested readings never end hits the time limit") {
            val (run, duration) =
                measureTimedValue { judge("${"env eval ".repeat(60)}git status", cwd) }

            run.exitCode shouldBe 2
            run.stderr shouldStartWith UNREADABLE.refusal
            duration shouldBeLessThan 15.seconds
        }
    }

    context("A hook that cannot judge blocks even a harmless command") {
        test("python3 is not on the PATH") {
            val run = judge("git status", cwd, mapOf("PATH" to repositories.path))

            run.exitCode shouldBe 2
            run.stderr shouldStartWith "Blocked: python3 is not on the PATH, so the destructive-git guard cannot run."
        }

        test("the script is missing") {
            val run = judge("git status", cwd, mapOf("CLAUDE_PROJECT_DIR" to repositories.path))

            run.exitCode shouldBe 2
        }

        test("the payload is not JSON") {
            val run =
                runHook(
                    command = hookCommand("PreToolUse", "block-destructive-git.py"),
                    payload = "{",
                    cwd = cwd,
                )

            run.exitCode shouldBe 2
        }
    }
})
