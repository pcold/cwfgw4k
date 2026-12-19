package com.cwfgw

import com.cwfgw.testing.HookRun
import com.cwfgw.testing.PROJECT_ROOT
import com.cwfgw.testing.SILENT_SUCCESS
import com.cwfgw.testing.hookCommand
import com.cwfgw.testing.runHook
import com.cwfgw.testing.sessionStart
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.io.File
import java.time.Duration
import java.time.Instant

private val NOT_ALPHANUMERIC = Regex("[^A-Za-z0-9]")

private fun nag(memory: File, entries: Int, lastSweep: String): HookRun =
    SILENT_SUCCESS.copy(
        stdout =
            "Memory sweep due: $entries entries in ${memory.path}/MEMORY.md, last sweep $lastSweep. " +
                "Run the memory-sweep skill.\n",
    )

class MemorySweepHookSpec : FunSpec({
    fun memory(entries: Int, sweptDaysAgo: Long?): File =
        tempdir().also { directory ->
            directory.resolve("MEMORY.md").writeText("# Index\n" + "- [Note](note.md)\n".repeat(entries))
            sweptDaysAgo?.let { days ->
                val stamp = directory.resolve(".last-sweep").apply { createNewFile() }
                stamp.setLastModified(Instant.now().minus(Duration.ofDays(days)).toEpochMilli()) shouldBe true
            }
        }

    fun runOn(memory: File): HookRun =
        runHook(
            command = hookCommand("SessionStart", "memory-sweep-due.sh"),
            payload = sessionStart(PROJECT_ROOT),
            cwd = PROJECT_ROOT,
            environment = mapOf("MEMORY_DIR" to memory.path),
        )

    test("silent when neither threshold is crossed") {
        runOn(memory(entries = 40, sweptDaysAgo = 29)) shouldBe SILENT_SUCCESS
    }

    test("nags and names the memory directory from the thirtieth day") {
        val memory = memory(entries = 2, sweptDaysAgo = 30)

        runOn(memory) shouldBe nag(memory, entries = 2, lastSweep = "30 days ago")
    }

    test("nags past forty entries, however recent the sweep") {
        val memory = memory(entries = 41, sweptDaysAgo = 0)

        runOn(memory) shouldBe nag(memory, entries = 41, lastSweep = "0 days ago")
    }

    test("nags when no sweep has ever run") {
        val memory = memory(entries = 0, sweptDaysAgo = null)

        runOn(memory) shouldBe nag(memory, entries = 0, lastSweep = "never")
    }

    test("silent when there is no memory to sweep") {
        runOn(tempdir()) shouldBe SILENT_SUCCESS
    }

    test("a worktree reads the memory Claude Code keeps under the main clone's path") {
        val home = tempdir()
        val mainClone = tempdir().canonicalFile
        val worktree = tempdir().resolve("worktree")
        git(mainClone, "init", "--quiet")
        val identity = arrayOf("-c", "user.name=Spec", "-c", "user.email=spec@example.com")
        git(mainClone, *identity, "commit", "--quiet", "--allow-empty", "--message", "base")
        git(mainClone, "worktree", "add", "--quiet", "--detach", worktree.path)
        val memory = home.resolve(".claude/projects/${mainClone.path.replace(NOT_ALPHANUMERIC, "-")}/memory")
        memory.mkdirs()
        memory.resolve("MEMORY.md").writeText("# Index\n")

        val run =
            runHook(
                command = hookCommand("SessionStart", "memory-sweep-due.sh"),
                payload = sessionStart(worktree),
                cwd = worktree,
                environment = mapOf("HOME" to home.path),
            )

        run shouldBe nag(memory, entries = 0, lastSweep = "never")
    }
})
