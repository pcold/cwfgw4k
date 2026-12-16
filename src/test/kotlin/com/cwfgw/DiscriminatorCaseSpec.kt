@file:OptIn(ExperimentalSerializationApi::class)

package com.cwfgw

import com.lemonappdev.konsist.api.KoModifier
import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import com.lemonappdev.konsist.api.declaration.combined.KoClassAndInterfaceAndObjectDeclaration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.serializer

/** A property `@SerialName` is a JSON key, so only the annotation on the variant declaration is read. */
class DiscriminatorCaseSpec :
    FunSpec({
        test("every sealed wire discriminator is lower_snake_case") {
            appSources.files.map { file -> file.repoPath }.shouldContain(ERROR_HANDLING)
            withClue(
                "Tag the variant with @SerialName in lower_snake_case. " +
                    "docs/ARCHITECTURE.md sealed-type discriminators. A property @SerialName is a key",
            ) {
                appSources.discriminatorViolations().shouldBeEmpty()
            }
        }

        test("a camelCase or UPPER variant serial name fails, and a property serial name does not") {
            val root = tempdir()
            root.resolve("Probe.kt").writeText(PROBE)
            root.resolve("Sibling.kt").writeText(SIBLING)
            val scope = Konsist.scopeFromExternalDirectory(root.absolutePath)
            scope.files.shouldNotBeEmpty()
            scope.discriminatorLabels() shouldContainExactly EXPECTED_LABELS
            val stripped =
                scope.discriminatorViolations().map { violation ->
                    violation.substringAfter(" ")
                }
            stripped.sorted() shouldContainExactly EXPECTED_VIOLATIONS
        }

        test("kotlinx uses the tag, or the qualified name when the variant has none") {
            kotlinxDiscriminatorValues(serializer<CompiledProbe>().descriptor) shouldContainExactly
                listOf("com.cwfgw.CompiledProbe.Bare", "wire_format")
        }
    })

private const val ERROR_HANDLING = "src/main/kotlin/com/cwfgw/http/ErrorHandling.kt"

private data class TypeKey(val packageName: String?, val name: String)

private data class WireDiscriminator(
    val path: String,
    val line: Int,
    val variant: String,
    val serialName: String,
) {
    fun label(): String = "$variant → $serialName"

    fun violation(): String = "$path:$line $variant → $serialName"
}

private fun KoScope.discriminatorLabels(): List<String> = sealedDiscriminators().map { it.label() }.sorted()

private fun KoScope.discriminatorViolations(): List<String> =
    sealedDiscriminators()
        .filterNot { discriminator -> isSnakeCase(discriminator.serialName) }
        .map { it.violation() }
        .sorted()

private fun KoScope.sealedDiscriminators(): List<WireDiscriminator> {
    val parents = sealedWireParents()
    return typeDeclarations().filter { declaration -> declaration.isWireVariant(parents) }.map { it.toDiscriminator() }
}

private fun KoScope.sealedWireParents(): Set<TypeKey> =
    typeDeclarations()
        .filter { declaration -> declaration.hasModifier(KoModifier.SEALED) && declaration.serializable() }
        .map { declaration -> TypeKey(declaration.packagee?.name, declaration.name) }
        .toSet()

private fun KoScope.typeDeclarations(): List<KoClassAndInterfaceAndObjectDeclaration> =
    classesAndInterfacesAndObjects(includeNested = true, includeLocal = true)

private fun String.lineNumber(): Int = substringBeforeLast(":").substringAfterLast(":").toInt()

private fun KoClassAndInterfaceAndObjectDeclaration.isWireVariant(knownParents: Set<TypeKey>): Boolean {
    if (hasModifier(KoModifier.SEALED) || !serializable()) return false
    val packageName = packagee?.name
    return parents().any { parent -> TypeKey(packageName, parent.name.substringAfterLast('.')) in knownParents }
}

private fun KoClassAndInterfaceAndObjectDeclaration.serializable(): Boolean =
    hasAnnotation { annotation -> annotation.name == "Serializable" }

private fun KoClassAndInterfaceAndObjectDeclaration.toDiscriminator(): WireDiscriminator =
    WireDiscriminator(
        path = containingFile.displayPath(),
        line = location.lineNumber(),
        variant = name,
        serialName = discriminatorValue(),
    )

private fun KoClassAndInterfaceAndObjectDeclaration.discriminatorValue(): String {
    val annotation = annotations.firstOrNull { it.name == "SerialName" }
    val raw = annotation?.arguments?.firstOrNull()?.value
    return raw?.unwrapKotlinString() ?: fullyQualifiedName ?: name
}

private fun String.unwrapKotlinString(): String = removeSurrounding("\"").removeSurrounding("'")

private fun KoFileDeclaration.displayPath(): String {
    val relative = repoPath
    return if (relative.startsWith("src/")) relative else name
}

private fun kotlinxDiscriminatorValues(descriptor: SerialDescriptor): List<String> {
    val holder =
        (0 until descriptor.elementsCount)
            .map(descriptor::getElementDescriptor)
            .firstOrNull { element -> element.kind == SerialKind.CONTEXTUAL }
            ?: error("${descriptor.serialName} is SEALED but carries no variant descriptor")
    return (0 until holder.elementsCount).map(holder::getElementName).sorted()
}

@Serializable
private sealed interface CompiledProbe {
    @Serializable
    @SerialName("wire_format")
    data object Kept : CompiledProbe

    @Serializable
    data object Bare : CompiledProbe
}

private val EXPECTED_LABELS =
    listOf(
        "Bare → com.example.sample.Outcome.Bare",
        "Camel → camelCase",
        "Fields → com.example.sample.Outcome.Fields",
        "Kept → wire_format",
        "SameLine → same_line",
        "SiblingCamel → siblingCamel",
        "TopCamel → topCamel",
        "Upper → UPPER",
        "UserCreated → user_created",
    )

private val EXPECTED_VIOLATIONS =
    listOf(
        "Bare → com.example.sample.Outcome.Bare",
        "Camel → camelCase",
        "Fields → com.example.sample.Outcome.Fields",
        "SiblingCamel → siblingCamel",
        "TopCamel → topCamel",
        "Upper → UPPER",
    )

private val PROBE =
    """
    package com.example.sample

    import kotlinx.serialization.SerialName
    import kotlinx.serialization.Serializable

    @Serializable
    @SerialName("camelCaseParent")
    sealed interface Outcome {
        @Serializable
        @SerialName("wire_format")
        data object Kept : Outcome

        @Serializable
        @SerialName("camelCase")
        data object Camel : Outcome

        @Serializable
        @SerialName("UPPER")
        data object Upper : Outcome

        @Serializable
        data object Bare : Outcome

        @Serializable
        data class Fields(
            @SerialName("not_a_discriminator") val createdAt: String,
        ) : Outcome

        data object NotWire : Outcome

        /*
        @Serializable
        @SerialName("commentedCamel")
        data object Commented : Outcome
        */
    }

    @SerialName("same_line")
    @Serializable
    data object SameLine : Outcome

    @Serializable
    @SerialName("topCamel")
    data object TopCamel : Outcome

    @Serializable
    data class Plain(
        @SerialName("also_not") val createdAt: String,
    )

    @SerialName("camelType")
    @Serializable
    data class Renamed(val label: String)

    sealed interface LoginLike {
        data object Invalid : LoginLike
    }

    @Serializable
    sealed class Event {
        @Serializable
        @SerialName("user_created")
        data object UserCreated : Event
    }
    """.trimIndent()

private val SIBLING =
    """
    package com.example.sample

    import kotlinx.serialization.SerialName
    import kotlinx.serialization.Serializable

    @Serializable
    @SerialName("siblingCamel")
    data class SiblingCamel(val margin: Int) : Outcome
    """.trimIndent()
