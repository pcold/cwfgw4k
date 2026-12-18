package com.cwfgw.testing

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File

internal data class HookRun(val exitCode: Int, val stdout: String, val stderr: String)

internal val SILENT_SUCCESS = HookRun(exitCode = 0, stdout = "", stderr = "")

internal val PROJECT_ROOT: File = File("").absoluteFile

internal fun claudeSettings(): JsonObject =
    Json.parseToJsonElement(PROJECT_ROOT.resolve(".claude/settings.json").readText()).jsonObject

internal fun hookEntries(event: String): List<JsonObject> =
    claudeSettings().getValue("hooks").jsonObject.getValue(event).jsonArray.map { entry -> entry.jsonObject }

internal fun JsonObject.hookCommands(): List<String> =
    getValue("hooks").jsonArray.map { hook -> hook.jsonObject.getValue("command").jsonPrimitive.content }

/** The wiring Claude Code runs, so an edit that breaks it in settings fails the spec that runs it. */
internal fun hookCommand(event: String, script: String): String =
    hookEntries(event).flatMap(JsonObject::hookCommands).single { command -> "/.claude/hooks/$script\"" in command }

/** stdin comes from a file because a hook that exits before reading would break a pipe. */
internal fun runHook(
    command: String,
    payload: String,
    cwd: File,
    environment: Map<String, String> = emptyMap(),
): HookRun {
    val stdinSource = File.createTempFile("claude-hook", ".stdin")
    val stderrSink = File.createTempFile("claude-hook", ".stderr")
    try {
        stdinSource.writeText(payload)
        val builder =
            ProcessBuilder("/bin/sh", "-c", command)
                .directory(cwd)
                .withoutDeveloperGitConfig()
                .redirectInput(stdinSource)
                .redirectError(stderrSink)
        builder.environment() += mapOf("CLAUDE_PROJECT_DIR" to PROJECT_ROOT.path) + environment
        val process = builder.start()
        val stdout = process.inputStream.bufferedReader().readText()
        return HookRun(exitCode = process.waitFor(), stdout = stdout, stderr = stderrSink.readText())
    } finally {
        stdinSource.delete()
        stderrSink.delete()
    }
}

internal fun preToolUse(command: String, cwd: File): String =
    buildJsonObject {
        put("session_id", "00000000-0000-4000-8000-000000000001")
        put("transcript_path", "/tmp/transcript.jsonl")
        put("cwd", cwd.path)
        put("hook_event_name", "PreToolUse")
        put("tool_name", "Bash")
        putJsonObject("tool_input") {
            put("command", command)
            put("description", "Run a command")
        }
    }.toString()

internal fun postToolUse(edited: File): String =
    buildJsonObject {
        put("session_id", "00000000-0000-4000-8000-000000000001")
        put("transcript_path", "/tmp/transcript.jsonl")
        put("cwd", edited.parent)
        put("hook_event_name", "PostToolUse")
        put("tool_name", "Edit")
        putJsonObject("tool_input") {
            put("file_path", edited.path)
            put("old_string", "before")
            put("new_string", "after")
        }
        putJsonObject("tool_response") { put("filePath", edited.path) }
    }.toString()

internal fun sessionStart(cwd: File): String =
    buildJsonObject {
        put("session_id", "00000000-0000-4000-8000-000000000001")
        put("transcript_path", "/tmp/transcript.jsonl")
        put("cwd", cwd.path)
        put("hook_event_name", "SessionStart")
        put("source", "startup")
    }.toString()

/** A developer's own aliases and push.default would otherwise decide what a hook sees. */
internal fun ProcessBuilder.withoutDeveloperGitConfig(): ProcessBuilder =
    apply {
        environment().keys.removeIf { name -> name.startsWith("GIT_") }
        environment() += mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1")
    }

internal fun File.writeExecutable(script: String) {
    parentFile.mkdirs()
    writeText(script)
    setExecutable(true) shouldBe true
}
