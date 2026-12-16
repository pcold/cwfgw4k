package com.cwfgw

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

private const val NO_COMMIT = "0000000000000000000000000000000000000000"
private const val NO_COMMIT_SHA256 = "0000000000000000000000000000000000000000000000000000000000000000"
private const val LOCAL_COMMIT = "1111111111111111111111111111111111111111"
private const val REMOTE_COMMIT = "2222222222222222222222222222222222222222"

private const val MERGED_BRANCH = "pcold/cwf-1-merged"
private const val NEW_BRANCH = "pcold/cwf-2-new"
private const val BADLY_NAMED_BRANCH = "fix-things"

private const val UNKNOWN_WARNING =
    "pre-push: warning: could not ask gh whether '$NEW_BRANCH' already merged."

private val ANSWER_FROM_MERGED_PRS =
    """
    cat >/dev/null
    case "$*" in
      *"--head $MERGED_BRANCH --state merged "*) echo 1 ;;
      *) echo 0 ;;
    esac
    """.trimIndent()

private val GH_WITHOUT_AN_ANSWER =
    mapOf(
        "gh cannot reach GitHub" to "echo 'error connecting to api.github.com' >&2; exit 1",
        "gh is not authenticated" to "echo 'To get started, please run: gh auth login' >&2; exit 4",
        "gh answers with something other than a count" to "echo '<html>'",
        "gh answers with nothing" to "exit 0",
    )

private val MAKE_REPOSITORY_WITH_REMOTE =
    """
    set -e
    git init -q --bare remote.git
    git init -q -b main work
    cd work
    git -c user.name=Test -c user.email=test@example.com commit -q --allow-empty -m initial
    git remote add origin ../remote.git
    git push -q origin main
    """.trimIndent()

private const val RECOVERY_COMMAND =
    "git fetch origin && git switch --no-track -c <user>/cwf-N-short-slug origin/main"

private data class PushRun(
    val exitCode: Int,
    val output: String,
)

private class StubGh(
    directory: File,
    script: String,
) {
    private val callLog = directory.resolve("calls")

    val searchPath: String = "${directory.path}:${System.getenv("PATH")}"

    val calls: List<String>
        get() = if (callLog.exists()) callLog.readLines() else emptyList()

    init {
        val gh = directory.resolve("gh")
        gh.writeText("#!/bin/sh\necho \"\$*\" >> '${callLog.path}'\n$script\n")
        gh.setExecutable(true)
    }
}

private fun createRef(
    remoteRef: String,
    localRef: String = remoteRef,
    remoteSha: String = NO_COMMIT,
): String = "$localRef $LOCAL_COMMIT $remoteRef $remoteSha"

private fun updateRef(remoteRef: String): String = "$remoteRef $LOCAL_COMMIT $remoteRef $REMOTE_COMMIT"

private fun deleteRef(remoteRef: String): String = "(delete) $NO_COMMIT $remoteRef $REMOTE_COMMIT"

/** Files rather than pipes: a hook that exits before reading its refs would break a stdin pipe. */
private fun run(
    directory: File,
    searchPath: String,
    stdin: String,
    vararg command: String,
): PushRun {
    val stdinSource = File.createTempFile("pre-push", ".stdin")
    val outputSink = File.createTempFile("pre-push", ".output")
    try {
        stdinSource.writeText(stdin)
        val builder =
            ProcessBuilder(*command)
                .directory(directory)
                .redirectInput(stdinSource)
                .redirectErrorStream(true)
                .redirectOutput(outputSink)
        val environment = builder.environment()
        environment.keys.removeAll { name -> name.startsWith("GIT_") }
        environment.putAll(
            mapOf(
                "GIT_CONFIG_GLOBAL" to "/dev/null",
                "GIT_CONFIG_NOSYSTEM" to "1",
                "PATH" to searchPath,
            ),
        )
        return PushRun(exitCode = builder.start().waitFor(), output = outputSink.readText())
    } finally {
        stdinSource.delete()
        outputSink.delete()
    }
}

private class HookFixture(
    val sandbox: File,
) {
    private val repository: File = sandbox.resolve("work")
    private val hooks = File(".githooks").absoluteFile

    fun stubGh(script: String = ANSWER_FROM_MERGED_PRS): StubGh {
        val directory = sandbox.resolve("gh-${System.nanoTime()}")
        check(directory.mkdirs()) { "could not create a directory for the stub gh" }
        return StubGh(directory, script)
    }

    fun push(
        searchPath: String,
        vararg refs: String,
    ): PushRun =
        run(
            repository,
            searchPath = searchPath,
            stdin = refs.joinToString(separator = "") { ref -> "$ref\n" },
            hooks.resolve("pre-push").path,
            "origin",
            "../remote.git",
        )

    fun gitPush(
        searchPath: String,
        branch: String,
    ): PushRun =
        run(
            repository,
            searchPath = searchPath,
            stdin = "",
            "git",
            "-c",
            "core.hooksPath=${hooks.path}",
            "push",
            "-q",
            "origin",
            "main:refs/heads/$branch",
        )

    fun branchesUnder(prefix: String): List<String> =
        run(
            sandbox.resolve("remote.git"),
            searchPath = System.getenv("PATH"),
            stdin = "",
            "git",
            "for-each-ref",
            "--format=%(refname:short)",
            "refs/heads/$prefix",
        ).output.lines().filter(String::isNotEmpty)
}

class PrePushHookSpec : FunSpec({
    val shared = HookFixture(tempdir())

    beforeSpec {
        run(
            shared.sandbox,
            searchPath = System.getenv("PATH"),
            stdin = "",
            "sh",
            "-c",
            MAKE_REPOSITORY_WITH_REMOTE,
        ) shouldBe PushRun(exitCode = 0, output = "")
    }

    refusesRecreatingMergedBranch(shared)
    allowsTheFirstPushOfANewBranch(shared)
    allowsWithoutAskingGh(shared)
    allowsWhenGhCannotAnswer(shared)
    allowsWhenGhHangs(shared)
    allowsWhenGhIsMissing(shared)
    refusesABadNameBeforeAskingGh(shared)
    pushesThroughGit()
})

private fun FunSpec.refusesRecreatingMergedBranch(fixture: HookFixture) {
    context("A push that would recreate a merged branch is refused") {
        withData(
            mapOf(
                "pushed on its own" to listOf(createRef("refs/heads/$MERGED_BRANCH")),
                "pushed from a local branch of another name" to
                    listOf(createRef("refs/heads/$MERGED_BRANCH", localRef = "refs/heads/$NEW_BRANCH")),
                "pushed after a branch that is fine" to
                    listOf(createRef("refs/heads/$NEW_BRANCH"), createRef("refs/heads/$MERGED_BRANCH")),
                "pushed when the absent remote sha is 64 zeros" to
                    listOf(createRef("refs/heads/$MERGED_BRANCH", remoteSha = NO_COMMIT_SHA256)),
            ),
        ) { refs ->
            val run = fixture.push(fixture.stubGh().searchPath, *refs.toTypedArray())

            withClue(run.output) { run.exitCode shouldBe 1 }
            run.output shouldStartWith "pre-push: branch '$MERGED_BRANCH' was already merged and deleted."
            run.output shouldContain "recreate it with no open PR"
            run.output shouldContain RECOVERY_COMMAND
            run.output shouldContain "--no-verify"
        }
    }
}

private fun FunSpec.allowsTheFirstPushOfANewBranch(fixture: HookFixture) {
    test("the first push of a new branch is allowed in silence, after one question") {
        val gh = fixture.stubGh()

        fixture.push(gh.searchPath, createRef("refs/heads/$NEW_BRANCH")) shouldBe PushRun(exitCode = 0, output = "")
        gh.calls shouldHaveSize 1
    }
}

private fun FunSpec.allowsWithoutAskingGh(fixture: HookFixture) {
    context("Allowed without asking gh") {
        withData(
            mapOf(
                "a branch still on the remote" to updateRef("refs/heads/$MERGED_BRANCH"),
                "deleting a branch" to deleteRef("refs/heads/$MERGED_BRANCH"),
                "a tag" to createRef("refs/tags/v1"),
                "main" to createRef("refs/heads/main"),
            ),
        ) { ref ->
            val gh = fixture.stubGh()

            fixture.push(gh.searchPath, ref) shouldBe PushRun(exitCode = 0, output = "")
            gh.calls.shouldBeEmpty()
        }
    }
}

private fun FunSpec.allowsWhenGhCannotAnswer(fixture: HookFixture) {
    context("Allowed with a warning when gh has no count") {
        withData(GH_WITHOUT_AN_ANSWER) { script ->
            val run = fixture.push(fixture.stubGh(script).searchPath, createRef("refs/heads/$NEW_BRANCH"))

            withClue(run.output) { run.exitCode shouldBe 0 }
            run.output shouldContain UNKNOWN_WARNING
        }
    }
}

private fun FunSpec.allowsWhenGhHangs(fixture: HookFixture) {
    test("gh hangs, so the hook times out and allows the push") {
        val gh = fixture.stubGh("exec sleep 60")

        val (run, duration) =
            measureTimedValue {
                fixture.push(gh.searchPath, createRef("refs/heads/$NEW_BRANCH"))
            }

        withClue(run.output) { run.exitCode shouldBe 0 }
        run.output shouldStartWith "pre-push: gh did not answer within 5s."
        run.output shouldContain UNKNOWN_WARNING
        duration shouldBeLessThan 20.seconds
    }
}

private fun FunSpec.allowsWhenGhIsMissing(fixture: HookFixture) {
    test("gh is not installed, so the hook warns and allows the push") {
        // Symlinks rather than a filtered PATH: gh may live in /usr/bin beside the tools the hook needs.
        val tools = fixture.sandbox.resolve("tools")
        check(tools.mkdirs()) { "could not create a directory for the tools the hook needs" }
        listOf("/bin/bash", "/bin/cat", "/bin/rm", "/bin/sleep", "/usr/bin/mktemp").forEach { path ->
            Files.createSymbolicLink(tools.resolve(File(path).name).toPath(), File(path).toPath())
        }

        val run = fixture.push(tools.path, createRef("refs/heads/$NEW_BRANCH"))

        withClue(run.output) { run.exitCode shouldBe 0 }
        run.output shouldContain "gh: command not found"
        run.output shouldContain UNKNOWN_WARNING
    }
}

private fun FunSpec.refusesABadNameBeforeAskingGh(fixture: HookFixture) {
    test("a badly named branch is refused before gh is asked") {
        val gh = fixture.stubGh()

        val run = fixture.push(gh.searchPath, createRef("refs/heads/$BADLY_NAMED_BRANCH"))

        withClue(run.output) { run.exitCode shouldBe 1 }
        run.output shouldStartWith "pre-push: branch '$BADLY_NAMED_BRANCH' does not match <user>/cwf-<num>-<slug>."
        run.output shouldContain "Use the issue's gitBranchName from Linear."
        gh.calls.shouldBeEmpty()
    }
}

private fun FunSpec.pushesThroughGit() {
    context("Through git push") {
        val fixture = HookFixture(tempdir())
        run(
            fixture.sandbox,
            searchPath = System.getenv("PATH"),
            stdin = "",
            "sh",
            "-c",
            MAKE_REPOSITORY_WITH_REMOTE,
        ) shouldBe PushRun(exitCode = 0, output = "")

        test("a merged branch stays deleted and a new one arrives") {
            val gh = fixture.stubGh()

            val refused = fixture.gitPush(gh.searchPath, MERGED_BRANCH)
            withClue(refused.output) { refused.exitCode shouldBe 1 }
            fixture.gitPush(gh.searchPath, NEW_BRANCH) shouldBe PushRun(exitCode = 0, output = "")
            fixture.branchesUnder("pcold") shouldBe listOf(NEW_BRANCH)
        }
    }
}
