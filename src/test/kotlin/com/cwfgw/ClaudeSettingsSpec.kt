package com.cwfgw

import com.cwfgw.testing.PROJECT_ROOT
import com.cwfgw.testing.claudeSettings
import com.cwfgw.testing.hookCommands
import com.cwfgw.testing.hookEntries
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val DENIED =
    mapOf(
        "Bash(git push --force*)" to listOf("git push --force", "git push --force-with-lease"),
        "Bash(git push * --force*)" to listOf("git push origin pcold/cwf-1-x --force"),
        "Bash(git push * +*)" to listOf("git push origin +pcold/cwf-1-x"),
        "Bash(git * push --force*)" to listOf("git -C ../main push --force"),
        "Bash(git commit --amend*)" to listOf("git commit --amend --no-edit"),
        "Bash(git * commit * --amend*)" to listOf("git -C ../main commit -a --amend"),
        "Bash(git reset --hard*)" to listOf("git reset --hard origin/main"),
        "Bash(git clean -fd*)" to listOf("git clean -fdx"),
        "Bash(gh pr merge*)" to listOf("gh pr merge", "gh pr merge 12 --squash --admin"),
        "Bash(gh pr * merge *)" to listOf("gh pr --repo acme/app merge 12"),
        "Bash(gh api */pulls/*/merge*)" to
            listOf(
                "gh api -X PUT repos/acme/app/pulls/12/merge",
                "gh api repos/acme/app/pulls/12/merge -f merge_method=squash",
            ),
        "Bash(gh api *mergePullRequest*)" to
            listOf("gh api graphql -f query='mutation { mergePullRequest(input: {}) { id } }'"),
        "Bash(gh api *enablePullRequestAutoMerge*)" to
            listOf("gh api graphql -f query='mutation { enablePullRequestAutoMerge(input: {}) { id } }'"),
        "Bash(npm --prefix*)" to listOf("npm --prefix ui install left-pad"),
        "Bash(npm * -C*)" to listOf("npm ci -C ui"),
        "Bash(rtk proxy *)" to listOf("rtk proxy git push --force"),
    )

private val EVERYDAY =
    listOf(
        "git status",
        "git commit -m 'CWF-1: Add the thing'",
        "git push -u origin pcold/cwf-1-x:pcold/cwf-1-x",
        "git reset --soft HEAD~1",
        "git clean -n",
        "gh pr view 12",
        "gh pr checks 12",
        "gh api repos/acme/app/pulls/12/comments -f body='Fixed in the merge commit abc1234.'",
        "gh api graphql -f query='{ viewer { login } }'",
        "npm ci",
        "npm run lint",
        "npx vitest run",
        "./gradlew check --rerun-tasks",
    )

private val HOOK_SCRIPT = Regex("""/\.claude/hooks/([\w.-]+)"""")

private val GRAPH_SUBCOMMAND = Regex("""code-review-graph (\w+)""")

private val TIME_LIMIT = Regex("""^TIME_LIMIT_SECONDS = (\d+)$""", RegexOption.MULTILINE)

private fun permissions(list: String): List<String> =
    claudeSettings().getValue("permissions").jsonObject.getValue(list).jsonArray
        .map { rule -> rule.jsonPrimitive.content }

/** code-review-graph has no script in this repo, so its subcommand names it. */
private fun hookName(command: String): String =
    HOOK_SCRIPT.find(command)?.destructured?.let { (script) -> script }
        ?: GRAPH_SUBCOMMAND.find(command)?.destructured?.let { (subcommand) -> "code-review-graph $subcommand" }
        ?: command

private fun wiring(event: String): List<Pair<String, List<String>>> =
    hookEntries(event).map { entry ->
        entry.getValue("matcher").jsonPrimitive.content to entry.hookCommands().map(::hookName)
    }

private fun ruleMatches(rule: String, command: String): Boolean =
    rule.removeSurrounding("Bash(", ")").split("*").joinToString(".*", transform = Regex::escape)
        .toRegex(RegexOption.DOT_MATCHES_ALL)
        .matches(command)

class ClaudeSettingsSpec : FunSpec({
    context("Denied") {
        DENIED.forEach { (rule, commands) ->
            context(rule) {
                test("is in the deny list") {
                    permissions("deny") shouldContain rule
                }

                withData(nameFn = { command -> "`$command`" }, commands) { command ->
                    ruleMatches(rule, command) shouldBe true
                }
            }
        }
    }

    context("Not denied") {
        withData(nameFn = { command -> "`$command`" }, EVERYDAY) { command ->
            permissions("deny").filter { rule -> ruleMatches(rule, command) } shouldBe emptyList()
        }
    }

    context("Hooks") {
        test("a Bash command is judged before it runs") {
            wiring("PreToolUse") shouldBe listOf("Bash" to listOf("block-destructive-git.py"))
        }

        test("the destructive-git hook gives up before Claude Code times it out and lets the command through") {
            val script = PROJECT_ROOT.resolve(".claude/hooks/block-destructive-git.py").readText()
            val timeLimit = TIME_LIMIT.find(script)?.destructured?.let { (seconds) -> seconds.toInt() }
            val hooks = hookEntries("PreToolUse").flatMap { entry -> entry.getValue("hooks").jsonArray }
            val guard = hooks.single { hook -> "block-destructive-git.py" in hook.jsonObject.toString() }

            timeLimit.shouldNotBeNull()
            guard.jsonObject.getValue("timeout").jsonPrimitive.int shouldBeGreaterThan timeLimit
        }

        test("an edit updates the code graph, and an Edit, Write or MultiEdit formats the UI") {
            wiring("PostToolUse") shouldBe
                listOf(
                    "Edit|Write" to listOf("code-review-graph update"),
                    "Edit|Write|MultiEdit" to listOf("format-ui.py"),
                )
        }

        test("a session opens with the code graph's status, the memory-sweep nag, and AGENTS.md") {
            wiring("SessionStart") shouldBe
                listOf(
                    "" to listOf("code-review-graph status"),
                    "" to listOf("memory-sweep-due.sh"),
                    "" to listOf("session-start-agents.sh"),
                )
        }
    }
})
