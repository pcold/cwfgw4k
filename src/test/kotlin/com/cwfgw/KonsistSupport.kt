package com.cwfgw

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.KoBaseDeclaration
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import com.lemonappdev.konsist.api.provider.KoContainingDeclarationProvider
import com.lemonappdev.konsist.api.provider.KoPathProvider
import com.lemonappdev.konsist.api.provider.modifier.KoVisibilityModifierProvider
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File

internal val appSources: KoScope by lazy { Konsist.scopeFromProduction(moduleName = "root", sourceSetName = "main") }

internal val KoPathProvider.repoPath: String get() = projectPath.removePrefix("/")

/**
 * A file that declares a `*Repository` interface, or a type whose parent is one. A file that only
 * mentions the type, the way `*Support.kt` does, is not one.
 */
internal fun KoScope.repositoryFiles(): List<KoFileDeclaration> {
    val names =
        interfaces(includeNested = true)
            .map { it.name }
            .filter { name -> name.endsWith("Repository") }
            .toSet()
    return files.filter { file ->
        file.classesAndInterfacesAndObjects(includeNested = true, includeLocal = true).any { declaration ->
            declaration.name in names || declaration.parents().any { parent -> parent.name in names }
        }
    }
}

// A string is matched before a comment, including a raw string that spans lines, so a // inside one stays code.
private val COMMENT_OR_STRING =
    Regex("""${'"'}""[\s\S]*?${'"'}""|"(?:\\.|[^"\\\n])*"|/\*[\s\S]*?\*/|//[^\n]*""")

/**
 * Comments blanked to spaces, so a rule that reads source still lines up with a declaration. Konsist resolves no
 * calls, which is why those rules read the text.
 */
internal fun codeOf(text: String): String =
    COMMENT_OR_STRING.replace(text) { match ->
        if (match.value.startsWith("\"")) match.value else " ".repeat(match.value.length)
    }

private val codeByPath: Map<String, String> by lazy { appSources.files.associate { it.repoPath to codeOf(it.text) } }

internal val KoFileDeclaration.code: String get() = codeByPath[repoPath] ?: codeOf(text)

internal fun KoBaseDeclaration.isPrivateOrInsidePrivate(): Boolean =
    generateSequence(this) { declaration ->
        // A file is its own containing declaration, and walking into it would not terminate.
        when (declaration) {
            is KoFileDeclaration -> null
            else -> (declaration as? KoContainingDeclarationProvider)?.containingDeclaration
        }
    }.any { (it as? KoVisibilityModifierProvider)?.hasPrivateModifier == true }

private val SNAKE_CASE = Regex("""^[a-z][a-z0-9]*(_[a-z0-9]+)*$""")

internal fun isSnakeCase(name: String): Boolean = SNAKE_CASE.matches(name)

/** A Konsist location is `path:line:column`. The line is the number between the last two colons. */
internal fun lineOf(location: String): Int = location.substringBeforeLast(':').substringAfterLast(':').toInt()

/** Inherited `GIT_*` is removed so a caller's `GIT_DIR` cannot point the scan at another checkout. */
internal fun trackedPaths(
    root: File,
    predicate: (String) -> Boolean = { true },
): List<String> =
    git(root, "ls-files", "-z")
        .split('\u0000')
        .filter { path -> path.isNotEmpty() && predicate(path) }
        .sorted()

internal fun git(
    root: File,
    vararg args: String,
): String {
    val command =
        buildList {
            add("git")
            addAll(args)
        }
    val process =
        ProcessBuilder(command)
            .directory(root)
            .redirectErrorStream(true)
            .apply {
                val names = environment().keys.filter { name -> name.startsWith("GIT_") }
                names.forEach { name -> environment().remove(name) }
                environment()["GIT_CONFIG_GLOBAL"] = "/dev/null"
                environment()["GIT_CONFIG_NOSYSTEM"] = "1"
            }.start()
    val output = process.inputStream.bufferedReader().use { reader -> reader.readText() }
    val status = process.waitFor()
    check(status == 0) { "git ${args.joinToString(" ")} exited $status under ${root.path}: $output" }
    return output
}

/**
 * [allowlist] may only shrink. The twin fails when an entry no longer breaks, so a fixed offender is deleted from
 * the set rather than left behind.
 */
internal fun FunSpec.allowlistedRule(
    rule: String,
    allowlistName: String,
    allowlist: Set<String>,
    fix: String,
    violations: () -> Collection<String>,
) {
    val found by lazy { violations().toSet() }
    test(rule) {
        withClue("$fix. Don't add to $allowlistName") {
            (found - allowlist).sorted().joinToString("\n") shouldBe ""
        }
    }
    test("every $allowlistName entry still breaks: $rule") {
        withClue("These are gone from the code. Delete them from $allowlistName") {
            (allowlist - found).sorted().joinToString("\n") shouldBe ""
        }
    }
}
