package com.cwfgw

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.combined.KoClassAndInterfaceAndObjectDeclaration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File

/**
 * Repository implementation visibility as a build failure. The jOOQ class is private, and specs use the factory.
 */
class RepositoryImplementationSpec : FunSpec({
    test("repository files resolve from production sources") {
        val repositories = appSources.repositoryFiles().map { file -> file.repoPath }
        withClue(repositories) {
            repositories.any { path ->
                path.endsWith("src/main/kotlin/com/cwfgw/golfers/GolferRepository.kt")
            } shouldBe true
        }
    }

    allowlistedRule(
        rule = "a repository implementation is private",
        allowlistName = "PUBLIC_REPOSITORY_IMPLEMENTATIONS",
        allowlist = PUBLIC_REPOSITORY_IMPLEMENTATIONS,
        fix = "Make the jOOQ class private. Specs use the factory",
        violations = { appSources.publicRepositoryImplementations() },
    )

    test("a public repository implementation is a violation, and a private class or a comment is not") {
        check(File("settings.gradle.kts").isFile) {
            "user.dir is not the repo root, so the fixture would not be where Konsist reads"
        }
        val relative = "build/konsist-repository-fixture"
        val dir = File(relative)
        dir.deleteRecursively()
        check(dir.mkdirs())
        try {
            File(dir, "Example.kt").writeText(EXAMPLE_FIXTURE)
            File(dir, "Mention.kt").writeText(MENTION_FIXTURE)
            val scope = Konsist.scopeFromDirectory(relative)
            val example = scope.files.first { file -> file.name == "Example" }

            scope.repositoryFiles().map { file -> file.name }.sorted() shouldContainExactly listOf("Example")
            scope.publicRepositoryImplementations().map { violation -> violation.substringAfter(" → ") } shouldBe
                listOf("PublicRepositoryImpl")
            example.text.shouldContain("CommentedRepositoryImpl")
            example.code.shouldNotContain("CommentedRepositoryImpl")
            example.code.shouldContain("private class PrivateRepositoryImpl")
        } finally {
            dir.deleteRecursively()
        }
    }

    test("a // line and a /* inside a raw string stay code, and a real comment is blanked") {
        val quotes = "\"\"\""
        val source =
            "val raw = $quotes\n" +
                "// kept\n" +
                "/* kept */\n" +
                "$quotes\n" +
                "// blanked\n" +
                "/* blanked */\n"
        val code = codeOf(source)

        code shouldContain "// kept"
        code shouldContain "/* kept */"
        code.shouldNotContain("// blanked")
        code.shouldNotContain("/* blanked")
    }
})

private val PUBLIC_REPOSITORY_IMPLEMENTATIONS: Set<String> = emptySet()

private fun KoScope.publicRepositoryImplementations(): List<String> =
    repositoryFiles().flatMap { file ->
        file.classesAndInterfacesAndObjects(includeNested = true, includeLocal = true).filter { declaration ->
            declaration.implementsRepository() && !declaration.isPrivateOrInsidePrivate()
        }.map { declaration -> "${file.repoPath} → ${declaration.name}" }
    }

private fun KoClassAndInterfaceAndObjectDeclaration.implementsRepository(): Boolean =
    parents().any { parent -> parent.name.endsWith("Repository") }

private val EXAMPLE_FIXTURE =
    """
    package fixture

    interface ExampleRepository

    class PublicRepositoryImpl : ExampleRepository

    private class PrivateRepositoryImpl : ExampleRepository

    // class CommentedRepositoryImpl : ExampleRepository
    """.trimIndent() + "\n"

private val MENTION_FIXTURE =
    """
    package fixture

    class ExampleSupport(
        private val repository: ExampleRepository,
    )
    """.trimIndent() + "\n"
