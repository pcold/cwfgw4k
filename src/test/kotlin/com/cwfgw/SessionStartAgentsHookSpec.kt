package com.cwfgw

import com.cwfgw.testing.HookRun
import com.cwfgw.testing.PROJECT_ROOT
import com.cwfgw.testing.hookCommand
import com.cwfgw.testing.runHook
import com.cwfgw.testing.sessionStart
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.io.File

private const val HOOK_OUTPUT_CAP = 10_000

private fun agentsFile(): File = PROJECT_ROOT.resolve("AGENTS.md")

private fun runAgentsHook(
    projectDir: File = PROJECT_ROOT,
    cwd: File = PROJECT_ROOT,
): HookRun =
    runHook(
        command = hookCommand("SessionStart", "session-start-agents.sh"),
        payload = sessionStart(cwd),
        cwd = cwd,
        environment = mapOf("CLAUDE_PROJECT_DIR" to projectDir.path),
    )

class SessionStartAgentsHookSpec : FunSpec({
    test("prints AGENTS.md") {
        val agents = agentsFile().readText()

        runAgentsHook() shouldBe HookRun(exitCode = 0, stdout = agents, stderr = "")
    }

    test("hook output and AGENTS.md stay under the session-start output cap") {
        val agents = agentsFile().readText()
        val run = runAgentsHook()

        agents.length shouldBeLessThan HOOK_OUTPUT_CAP
        run.stdout.length shouldBeLessThan HOOK_OUTPUT_CAP
    }

    test("a missing AGENTS.md does not fail session start") {
        val projectDir = tempdir()
        projectDir.resolve(".claude/hooks").mkdirs()
        PROJECT_ROOT.resolve(".claude/hooks/session-start-agents.sh")
            .copyTo(projectDir.resolve(".claude/hooks/session-start-agents.sh"))

        runAgentsHook(projectDir = projectDir, cwd = projectDir) shouldBe
            HookRun(exitCode = 0, stdout = "", stderr = "")
    }
})
