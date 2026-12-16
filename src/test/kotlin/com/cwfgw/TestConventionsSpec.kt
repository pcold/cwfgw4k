package com.cwfgw

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe

private const val FUN_SPEC_IMPORT = "io.kotest.core.spec.style.FunSpec"

private const val DETEKT_SPEC = "detekt-rules/src/test/kotlin/com/cwfgw/detekt/KDocLengthSpec.kt"

private val SPEC_STYLE_IMPORT = Regex("""io\.kotest\.core\.spec\.style\.([A-Z]\w*|\*)""")

class TestConventionsSpec :
    FunSpec({
        test("every Kotest spec is a FunSpec") {
            val files = testKotlinFiles()
            val paths = files.map { file -> file.repoPath }
            withClue(paths.filter { path -> "detekt-rules" in path }) {
                paths.shouldContain(DETEKT_SPEC)
            }
            val styleImports = kotestStyleImports(files)
            styleImports.shouldNotBeEmpty()
            withClue("Write the spec as a FunSpec, the one style the suite uses") {
                kotestStyleViolations(styleImports) shouldBe emptyList()
            }
        }

        test("a DescribeSpec import is reported and a FunSpec import is not") {
            val root = tempdir()
            root.resolve("Bad.kt").writeText(DESCRIBE_FILE)
            root.resolve("Good.kt").writeText(FUN_FILE)
            val files = Konsist.scopeFromExternalDirectory(root.absolutePath).files
            files.shouldNotBeEmpty()
            kotestStyleViolations(kotestStyleImports(files)).map { violation ->
                violation.substringAfter("→ ")
            } shouldContainExactly listOf("io.kotest.core.spec.style.DescribeSpec")
        }
    })

private fun testKotlinFiles(): List<KoFileDeclaration> =
    Konsist.scopeFromTest(moduleName = "root").files + Konsist.scopeFromTest(moduleName = "detekt-rules").files

private fun kotestStyleImports(files: List<KoFileDeclaration>): List<String> =
    files.flatMap { file ->
        file.imports
            .filter { import -> SPEC_STYLE_IMPORT.matches(import.name) }
            .map { import -> "${file.repoPath} → ${import.name}" }
    }

private fun kotestStyleViolations(styleImports: List<String>): List<String> =
    styleImports.filterNot { import -> import.endsWith(FUN_SPEC_IMPORT) }

private val DESCRIBE_FILE =
    """
    package probe

    import io.kotest.core.spec.style.DescribeSpec

    class BadSpec : DescribeSpec({
        test("bad") { }
    })
    """.trimIndent()

private val FUN_FILE =
    """
    package probe

    import io.kotest.core.spec.style.FunSpec

    class GoodSpec : FunSpec({
        test("good") { }
    })
    """.trimIndent()
