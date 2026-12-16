package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/**
 * A word counts only when the resolved type bears it out, so `charSet: Charset` and `waitlist` pass. Reads the
 * names that hold a value; a function or a class named for what it builds is left alone.
 */
public class TypeEncodedName(
    config: Config,
) : Rule(config, "A name says what a value is for, not what type it has."),
    RequiresAnalysisApi {
    override fun visitNamedDeclaration(declaration: KtNamedDeclaration) {
        super.visitNamedDeclaration(declaration)
        if (declaration !is KtProperty &&
            declaration !is KtParameter &&
            declaration !is KtDestructuringDeclarationEntry
        ) {
            return
        }
        val name = declaration.name ?: return
        val claims = typeClaimsIn(name)
        val encodesType =
            name.startsWith("m_") ||
                (claims.isNotEmpty() && analyze(declaration) { claims.any { holds -> holds(declaration.returnType) } })
        if (!encodesType) return
        report(Finding(Entity.from(declaration), "`$name` spells its type; name it for what it holds"))
    }
}

private typealias TypeClaim = KaSession.(KaType) -> Boolean

/** A name that is one word, such as `list`, says nothing but has nothing to strip the type off. */
private fun typeClaimsIn(name: String): List<TypeClaim> {
    val words = name.split(WORD_BOUNDARY).filter(String::isNotEmpty).map(String::lowercase)
    if (words.size < 2) return emptyList()
    return listOfNotNull(CLAIMED_BY_FIRST_WORD[words.firstOrNull()], CLAIMED_BY_LAST_WORD[words.lastOrNull()])
}

private val WORD_BOUNDARY = Regex("_|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")

private val LIST: TypeClaim = { type -> type.isSubtypeOf(ClassId.fromString("kotlin/collections/List")) }

private val STRING: TypeClaim = { type -> normalized(type).isStringType }

private val CLAIMED_BY_FIRST_WORD: Map<String, TypeClaim> = mapOf("lst" to LIST, "str" to STRING)

private val CLAIMED_BY_LAST_WORD: Map<String, TypeClaim> =
    mapOf(
        "list" to LIST,
        "map" to { type -> type.isSubtypeOf(ClassId.fromString("kotlin/collections/Map")) },
        "set" to { type -> type.isSubtypeOf(ClassId.fromString("kotlin/collections/Set")) },
        "array" to { type -> type.arrayElementType != null },
        "str" to STRING,
        "string" to STRING,
        "opt" to { type -> type.isMarkedNullable || type.isSubtypeOf(ClassId.fromString("java/util/Optional")) },
    )
