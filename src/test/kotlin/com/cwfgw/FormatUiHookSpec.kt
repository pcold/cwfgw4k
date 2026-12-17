package com.cwfgw

import com.cwfgw.testing.HookRun
import com.cwfgw.testing.PROJECT_ROOT
import com.cwfgw.testing.SILENT_SUCCESS
import com.cwfgw.testing.hookCommand
import com.cwfgw.testing.postToolUse
import com.cwfgw.testing.runHook
import com.cwfgw.testing.writeExecutable
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.test.Enabled
import io.kotest.datatest.withData
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

private const val UNFORMATTED = "export const name = \"Ada\""

private const val FORMATTED = "export const name = 'Ada';\n"

private const val STUB_PRETTIER = """#!/bin/sh
for file; do :; done
echo formatted >"${'$'}file"
"""

private const val FAILING_PRETTIER = """#!/bin/sh
exit 2
"""

private const val HOOK = ".claude/hooks/format-ui.py"

private const val PRETTIER = "ui/node_modules/.bin/prettier"

private fun installedPrettier(): File? {
    val commonDir = git(PROJECT_ROOT, "rev-parse", "--path-format=absolute", "--git-common-dir").trim()
    return listOf(PROJECT_ROOT, File(commonDir).absoluteFile.parentFile)
        .map { checkout -> checkout.resolve("ui/node_modules/prettier") }
        .firstOrNull { candidate -> candidate.resolve("bin/prettier.cjs").exists() }
}

/** Copied, not linked: `check` runs `npm ci` beside this spec and empties ui/node_modules while it works. */
private fun installRealPrettier(project: File): Boolean {
    val installed = installedPrettier() ?: return false
    listOf("package.json", "prettier.config.js", ".prettierignore").forEach { config ->
        PROJECT_ROOT.resolve("ui/$config").copyTo(project.resolve("ui/$config"))
    }
    installed.copyRecursively(project.resolve("ui/node_modules/prettier"), onError = { _, _ -> OnErrorAction.SKIP })
    val executable = project.resolve(PRETTIER)
    executable.parentFile.mkdirs()
    Files.createSymbolicLink(executable.toPath(), Path.of("../prettier/bin/prettier.cjs"))
    executable.setExecutable(true)
    val probe =
        ProcessBuilder("/bin/sh", "-c", "echo 'a' | $PRETTIER --stdin-filepath ui/probe.ts")
            .directory(project)
            .start()
    return probe.waitFor() == 0
}

class FormatUiHookSpec : FunSpec({
    fun project(prettier: String?): File =
        tempdir().also { root ->
            PROJECT_ROOT.resolve(HOOK).copyTo(root.resolve(HOOK))
            prettier?.let { script -> root.resolve(PRETTIER).writeExecutable(script) }
        }

    fun runOn(edited: File, project: File): HookRun =
        runHook(
            command = hookCommand("PostToolUse", "format-ui.py"),
            payload = postToolUse(edited),
            cwd = project,
            environment = mapOf("CLAUDE_PROJECT_DIR" to project.path),
        )

    fun File.edit(path: String): File =
        resolve(path).also { file ->
            file.parentFile.mkdirs()
            file.writeText(UNFORMATTED)
        }

    test("a file under ui/ is handed to the project's Prettier") {
        val project = project(STUB_PRETTIER)
        val edited = project.edit("ui/src/name.ts")

        runOn(edited, project) shouldBe SILENT_SUCCESS
        edited.readText() shouldBe "formatted\n"
    }

    context("Left alone") {
        withData("src/main/name.ts", "ui-notes/name.ts", "ui/../docs/name.ts", "name.ts") { path ->
            val project = project(STUB_PRETTIER)
            val edited = project.edit(path)

            runOn(edited, project) shouldBe SILENT_SUCCESS
            edited.readText() shouldBe UNFORMATTED
        }

        test("another checkout's ui/") {
            val project = project(STUB_PRETTIER)
            val edited = project(STUB_PRETTIER).edit("ui/src/name.ts")

            runOn(edited, project) shouldBe SILENT_SUCCESS
            edited.readText() shouldBe UNFORMATTED
        }
    }

    context("The edit stands when") {
        test("Prettier is not installed") {
            val project = project(prettier = null)
            val edited = project.edit("ui/src/name.ts")

            runOn(edited, project) shouldBe SILENT_SUCCESS
            edited.readText() shouldBe UNFORMATTED
        }

        test("Prettier fails") {
            val project = project(FAILING_PRETTIER)

            runOn(project.edit("ui/src/name.ts"), project) shouldBe SILENT_SUCCESS
        }

        test("the script is missing") {
            val project = project(STUB_PRETTIER)
            project.resolve(HOOK).delete()

            runOn(project.edit("ui/src/name.ts"), project).exitCode shouldBe 0
        }

        test("the payload is not JSON") {
            runHook(hookCommand("PostToolUse", "format-ui.py"), payload = "{", cwd = PROJECT_ROOT).exitCode shouldBe 0
        }
    }

    context("With the real Prettier and this repo's config") {
        val project by lazy { project(prettier = null) }
        val ifInstalled by lazy {
            if (installRealPrettier(project)) Enabled.enabled else Enabled.disabled("no working Prettier to copy")
        }

        test("TypeScript is rewritten in the house style").config(enabledOrReasonIf = { ifInstalled }) {
            val edited = project.edit("ui/src/name.ts")

            runOn(edited, project) shouldBe SILENT_SUCCESS
            edited.readText() shouldBe FORMATTED
        }

        mapOf("ui/README.md" to "ignored by .prettierignore", "ui/logo.bin" to "no parser").forEach { (path, why) ->
            test("$path is left alone: $why").config(enabledOrReasonIf = { ifInstalled }) {
                val edited = project.edit(path)

                runOn(edited, project) shouldBe SILENT_SUCCESS
                edited.readText() shouldBe UNFORMATTED
            }
        }

        test("a file that does not parse is left for the gate").config(enabledOrReasonIf = { ifInstalled }) {
            val edited = project.edit("ui/src/broken.ts").apply { writeText("export const = {") }

            runOn(edited, project) shouldBe SILENT_SUCCESS
            edited.readText() shouldBe "export const = {"
        }
    }
})
