package com.cwfgw

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration
import com.lemonappdev.konsist.api.declaration.KoParameterDeclaration
import com.lemonappdev.konsist.api.declaration.KoPropertyDeclaration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

private val MUTABLE_COLLECTION =
    Regex("""\b(Mutable(List|Set|Map|Collection)|(Linked)?Hash(Map|Set)|ArrayList)\b""")

class DeclarationRulesSpec :
    FunSpec({
        test("no non-private signature exposes a mutable collection type") {
            val signatures = mutableSignatures(appSources)
            signatures.shouldNotBeEmpty()
            withClue("Expose List, Set, or Map. Keep the mutable collection private or local") {
                mutableCollectionViolations(signatures) shouldBe emptyList()
            }
        }

        test("a public MutableList parameter is reported and a private one is not") {
            val root = tempdir()
            root.resolve("Probe.kt").writeText(MUTABLE_PROBE)
            val scope = Konsist.scopeFromExternalDirectory(root.absolutePath)
            scope.files.shouldNotBeEmpty()
            val violations = mutableCollectionViolations(mutableSignatures(scope)).joinToString("\n")
            violations.shouldContain("take(")
            violations.shouldNotContain("hide(")
        }
    })

private fun mutableCollectionViolations(signatures: List<Pair<String, String>>): List<String> =
    signatures
        .filter { (_, type) -> MUTABLE_COLLECTION.containsMatchIn(type) }
        .map { (declaration, type) -> "$declaration: $type" }

private fun mutableSignatures(scope: KoScope): List<Pair<String, String>> {
    val functionTypes =
        nonPrivateFunctions(scope).flatMap { function ->
            function.parameters.map { parameter ->
                "${function.repoPath} → ${function.name}(${parameter.name})" to parameter.type.text
            } +
                listOfNotNull(
                    function.returnType?.let { type -> "${function.repoPath} → ${function.name}()" to type.text },
                )
        }
    val constructorTypes =
        nonPrivateConstructorParameters(scope).map { parameter ->
            "${parameter.repoPath} → ${parameter.name}" to parameter.type.text
        }
    val propertyTypes =
        nonPrivateProperties(scope).mapNotNull { property ->
            property.type?.let { type -> "${property.repoPath} → ${property.name}" to type.text }
        }
    return functionTypes + constructorTypes + propertyTypes
}

private fun nonPrivateFunctions(scope: KoScope): List<KoFunctionDeclaration> =
    scope.functions(includeNested = true, includeLocal = false).filterNot { function ->
        function.isPrivateOrInsidePrivate()
    }

private fun nonPrivateConstructorParameters(scope: KoScope): List<KoParameterDeclaration> =
    scope
        .classes(includeNested = true)
        .flatMap { klass -> listOfNotNull(klass.primaryConstructor) + klass.secondaryConstructors }
        .filterNot { constructor -> constructor.isPrivateOrInsidePrivate() }
        .flatMap { constructor -> constructor.parameters }

private fun nonPrivateProperties(scope: KoScope): List<KoPropertyDeclaration> =
    scope.properties(includeNested = true).filterNot { property ->
        property.isPrivateOrInsidePrivate() || property.containingDeclaration is KoFunctionDeclaration
    }

private val MUTABLE_PROBE =
    """
    package probe

    fun take(xs: MutableList<String>): Unit = Unit

    private fun hide(xs: MutableList<String>): Unit = Unit
    """.trimIndent()
