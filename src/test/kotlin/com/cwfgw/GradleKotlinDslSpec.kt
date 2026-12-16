package com.cwfgw

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import java.io.File

private val GROOVY_GRADLE_SCRIPT = setOf("build.gradle", "settings.gradle")

private fun groovyGradleScripts(root: File): List<String> =
    trackedPaths(root) { path -> path.substringAfterLast('/') in GROOVY_GRADLE_SCRIPT }

private fun writeRepo(
    root: File,
    vararg paths: String,
) {
    git(root, "init", "-q", "-b", "main")
    paths.forEach { path ->
        val file = File(root, path)
        file.parentFile?.mkdirs()
        file.writeText("// probe\n")
    }
    git(root, "add", "-A")
}

class GradleKotlinDslSpec :
    FunSpec({
        test("the repo tracks no Groovy build.gradle or settings.gradle") {
            withClue("Rename it to build.gradle.kts or settings.gradle.kts") {
                groovyGradleScripts(File("").absoluteFile) shouldBe emptyList()
            }
        }

        test("a Groovy build.gradle or settings.gradle anywhere in the tree is reported") {
            val root = tempdir()
            writeRepo(
                root,
                "build.gradle",
                "settings.gradle.kts",
                "nested/settings.gradle",
                "nested/build.gradle.kts",
            )

            groovyGradleScripts(root) shouldBe listOf("build.gradle", "nested/settings.gradle")
        }
    })
