package com.cwfgw

import com.lemonappdev.konsist.api.KoModifier
import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration
import com.lemonappdev.konsist.api.declaration.KoParentDeclaration
import com.lemonappdev.konsist.api.declaration.combined.KoClassAndInterfaceAndObjectDeclaration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

private const val SERIALIZATION_PACKAGE = "com.cwfgw.serialization"

private const val DOMAIN_RESULT = "com.cwfgw.result.Result"

private val KOTLIN_RESULT = Regex("""\bkotlin\.Result\b""")

private val ANONYMOUS_SERIALIZER = Regex("""\bobject\s*:[^{]*\bKSerializer\b""")

class SourceRulesSpec :
    FunSpec({
        test("no function returns kotlin.Result") {
            val functions = productionAndTestFunctions()
            functions.shouldNotBeEmpty()
            withClue("Return com.cwfgw.result.Result<T, E>. kotlin.Result carries no typed error") {
                kotlinResultViolations(functions) shouldBe emptyList()
            }
        }

        test("kotlin.Result is a violation and com.cwfgw.result.Result is not") {
            val root = tempdir()
            root.resolve("KotlinResult.kt").writeText(KOTLIN_RESULT_FILE)
            root.resolve("DomainResult.kt").writeText(DOMAIN_RESULT_FILE)
            val scope = Konsist.scopeFromExternalDirectory(root.absolutePath)
            val violations = kotlinResultViolations(scope.functions(includeNested = true, includeLocal = true))
            violations.size shouldBe 1
            violations.single() shouldContain "KotlinResult.kt"
        }

        test("no repository function is suspend") {
            val suspending =
                repositoryFunctions(appSources)
                    .filter { function -> function.hasSuspendModifier }
                    .map { function -> "${function.repoPath} → ${function.name}" }
            withClue("Drop suspend. A repository function runs inside the Transactor block, which cannot suspend") {
                suspending shouldBe emptyList()
            }
        }

        test("a suspend function on a repository type is a violation and a plain one is not") {
            val root = tempdir()
            root.resolve("Repo.kt").writeText(REPOSITORY_FILE)
            val scope = Konsist.scopeFromExternalDirectory(root.absolutePath)
            val violations =
                repositoryFunctions(scope)
                    .filter { function -> function.hasSuspendModifier }
                    .map { function -> function.name }
            violations shouldBe listOf("load")
        }

        test("a custom serializer lives in com.cwfgw.serialization") {
            val named = serializerTypes(listOf(appSources, Konsist.scopeFromTest()))
            named.shouldNotBeEmpty()
            val names = named.map { declaration -> declaration.name }
            names.shouldContain("UserRoleSerializer")
            names.shouldContain("TournamentStatusSerializer")
            withClue(
                "A reusable serializer moves to com.cwfgw.serialization. " +
                    "An enum tag codec may stay in the enum's file",
            ) {
                serializerPlacementViolations(named, appSources.files) shouldBe emptyList()
            }
        }

        test("an enum tag codec may stay beside its enum, and a serializer of another type may not") {
            val root = tempdir()
            root.resolve("ProbeStatus.kt").writeText(ENUM_CODEC_FILE)
            root.resolve("Orphan.kt").writeText(ORPHAN_SERIALIZER_FILE)
            val scope = Konsist.scopeFromExternalDirectory(root.absolutePath)
            val named = serializerTypes(listOf(scope))
            named.map { declaration -> declaration.name }.shouldContain("ProbeStatusSerializer")
            named.map { declaration -> declaration.name }.shouldContain("OrphanSerializer")
            val violations = serializerPlacementViolations(named, scope.files).joinToString("\n")
            violations.shouldContain("OrphanSerializer")
            violations.shouldNotContain("ProbeStatusSerializer")
        }

        test("ApiFixture has no member function") {
            val fixtures = apiFixtures(Konsist.scopeFromTest())
            fixtures.shouldNotBeEmpty()
            withClue("Make it a top-level fun ApiFixture.seedX. A member hides a same-named extension") {
                apiFixtureMemberViolations(fixtures) shouldBe emptyList()
            }
        }

        test("a member seed on ApiFixture is a violation and an extension is not") {
            val root = tempdir()
            root.resolve("Fixture.kt").writeText(FIXTURE_FILE)
            val scope = Konsist.scopeFromExternalDirectory(root.absolutePath)
            scope.functions(includeNested = true, includeLocal = true).count { function ->
                function.name == "seedX"
            } shouldBe 2
            apiFixtureMemberViolations(apiFixtures(scope)).map { violation ->
                violation.substringAfter("→ ")
            } shouldBe listOf("seedX")
        }
    })

private fun productionAndTestFunctions(): List<KoFunctionDeclaration> =
    appSources.functions(includeNested = true, includeLocal = true) +
        Konsist.scopeFromTest().functions(includeNested = true, includeLocal = true)

private fun kotlinResultViolations(functions: List<KoFunctionDeclaration>): List<String> =
    functions
        .filter { function -> function.returnsKotlinResult() }
        .map { function -> "${function.repoPath} → ${function.name}" }

private fun repositoryFunctions(scope: KoScope): List<KoFunctionDeclaration> {
    val files = scope.repositoryFiles()
    files.shouldNotBeEmpty()
    val functions = files.flatMap { file -> file.functions(includeNested = true, includeLocal = true) }
    functions.shouldNotBeEmpty()
    return functions
}

private fun serializerTypes(scopes: List<KoScope>): List<KoClassAndInterfaceAndObjectDeclaration> =
    scopes.flatMap { scope ->
        scope.classesAndInterfacesAndObjects(includeNested = true, includeLocal = true).filter { declaration ->
            declaration.parents().any { parent -> parent.isKSerializer() }
        }
    }

private fun serializerPlacementViolations(
    named: List<KoClassAndInterfaceAndObjectDeclaration>,
    files: List<KoFileDeclaration>,
): List<String> =
    named
        .filterNot { declaration ->
            declaration.packagee?.name == SERIALIZATION_PACKAGE || declaration.isEnumTagCodec()
        }.map { declaration -> "${declaration.repoPath} → ${declaration.name}" } +
        files
            .filter { file -> file.serializerIsAnonymousAndOutsidePackage() }
            .map { file -> "${file.repoPath} → object : KSerializer" }

private fun KoClassAndInterfaceAndObjectDeclaration.isEnumTagCodec(): Boolean {
    val argument = serializerTypeArgument() ?: return false
    return containingFile
        .classesAndInterfacesAndObjects(includeNested = true, includeLocal = true)
        .filter { declaration -> declaration.hasModifier(KoModifier.ENUM) }
        .any { declaration -> declaration.name == argument }
}

private fun KoClassAndInterfaceAndObjectDeclaration.serializerTypeArgument(): String? {
    val parent = parents().firstOrNull { candidate -> candidate.isKSerializer() } ?: return null
    val raw = if ('<' in parent.name) parent.name else parent.text
    val open = raw.indexOf('<')
    val close = raw.lastIndexOf('>')
    if (open < 0 || close <= open) return null
    return raw.substring(open + 1, close).substringBefore('<').substringAfterLast('.').trim().removeSuffix("?")
}

private fun KoFileDeclaration.serializerIsAnonymousAndOutsidePackage(): Boolean =
    packagee?.name != SERIALIZATION_PACKAGE && ANONYMOUS_SERIALIZER.containsMatchIn(code)

private fun KoParentDeclaration.isKSerializer(): Boolean {
    val raw = name.substringBefore("<").substringBefore("?").trim()
    return raw == "KSerializer" || raw.endsWith(".KSerializer")
}

private fun apiFixtures(scope: KoScope): List<KoClassAndInterfaceAndObjectDeclaration> =
    scope.classes(includeNested = true).filter { klass ->
        klass.name == "ApiFixture" && klass.packagee?.name == "com.cwfgw.testing"
    }

private fun apiFixtureMemberViolations(
    fixtures: List<KoClassAndInterfaceAndObjectDeclaration>,
): List<String> =
    fixtures.flatMap { klass ->
        klass.functions(includeNested = false).map { function -> "${function.repoPath} → ${function.name}" }
    }

private fun KoFunctionDeclaration.returnsKotlinResult(): Boolean {
    val type = returnType ?: return false
    val text = type.text
    if (KOTLIN_RESULT.containsMatchIn(text)) return true
    val raw = type.name.substringBefore("<").substringBefore("?").trim()
    if (raw != "Result" || argumentCount(text) != 1) return false
    return !containingFile.seesDomainResult()
}

private fun argumentCount(typeText: String): Int {
    val open = typeText.indexOf('<')
    val close = typeText.lastIndexOf('>')
    if (open < 0 || close <= open) return 0
    val inner = typeText.substring(open + 1, close)
    if (inner.isBlank()) return 0
    var depth = 0
    var count = 1
    for (char in inner) {
        when (char) {
            '<' -> depth += 1
            '>' -> depth -= 1
            ',' -> if (depth == 0) count += 1
        }
    }
    return count
}

private fun KoFileDeclaration.seesDomainResult(): Boolean {
    if (packagee?.name == "com.cwfgw.result") return true
    return imports.any { import ->
        import.name == DOMAIN_RESULT ||
            import.name == "com.cwfgw.result.*" ||
            (import.name == "com.cwfgw.result" && import.isWildcard)
    }
}

private val KOTLIN_RESULT_FILE =
    """
    package probe

    fun parsed(): kotlin.Result<Int> = error("unused")
    """.trimIndent()

private val DOMAIN_RESULT_FILE =
    """
    package probe

    import com.cwfgw.result.Result

    fun parsed(): Result<Int, String> = error("unused")
    """.trimIndent()

private val REPOSITORY_FILE =
    """
    package probe

    interface SomethingRepository

    class SqlSomethingRepository : SomethingRepository {
        suspend fun load(): Int = 1

        fun save(): Int = 1
    }
    """.trimIndent()

private val ENUM_CODEC_FILE =
    """
    package probe

    import kotlinx.serialization.KSerializer

    enum class ProbeStatus { On }

    object ProbeStatusSerializer : KSerializer<ProbeStatus> {
        fun unused(): Unit = Unit
    }
    """.trimIndent()

private val ORPHAN_SERIALIZER_FILE =
    """
    package probe

    import kotlinx.serialization.KSerializer

    object OrphanSerializer : KSerializer<String> {
        fun unused(): Unit = Unit
    }
    """.trimIndent()

private val FIXTURE_FILE =
    """
    package com.cwfgw.testing

    class ApiFixture {
        fun seedX(): Unit = Unit
    }

    fun ApiFixture.seedX(): Unit = Unit
    """.trimIndent()
