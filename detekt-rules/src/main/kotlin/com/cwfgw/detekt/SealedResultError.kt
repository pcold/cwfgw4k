package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtTypeReference

/**
 * A type parameter passes as the error type, because `Result`'s own combinators are generic over it, and so
 * does `Nothing`, which is what `Ok` fixes it to. So does a final leaf of a sealed hierarchy: the signature
 * names the one variant it can produce, and its caller widens it to the sealed parent.
 */
public class SealedResultError(
    config: Config,
) : Rule(config, "A Result's error type is an exhaustive sealed hierarchy."),
    RequiresAnalysisApi {
    override fun visitTypeReference(typeReference: KtTypeReference) {
        super.visitTypeReference(typeReference)
        val error = analyze(typeReference) { unsealedError(typeReference.type) } ?: return
        report(Finding(Entity.from(typeReference), unsealedMessage(error)))
    }

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        val message = analyze(function) { returnProblem(function) } ?: return
        report(Finding(Entity.atName(function), message))
    }
}

private const val RESULT = "com.cwfgw.result.Result"

private fun unsealedMessage(error: String): String =
    "`$error` is not a sealed error hierarchy, so a `when` over it cannot be exhaustive"

private fun KaSession.returnProblem(function: KtNamedFunction): String? {
    val returned = function.symbol.returnType
    return when {
        (normalized(returned) as? KaClassType)?.qualifiedName() == "kotlin.Result" ->
            "kotlin.Result is Throwable-bound and carries no typed error; return $RESULT<T, E>"
        // A declared type is visited as a type reference, where the nested ones are too.
        function.hasDeclaredReturnType() -> null
        else -> unsealedError(returned)?.let(::unsealedMessage)
    }
}

/** The short name of the error type that breaks the rule, or null when [type] holds it or is no Result. */
private fun KaSession.unsealedError(type: KaType): String? {
    val result = normalized(type) as? KaClassType ?: return null
    if (result.qualifiedName() != RESULT) return null
    val error = result.typeArguments.lastOrNull()?.type ?: return null
    val symbol = (normalized(error) as? KaClassType)?.symbol as? KaNamedClassSymbol ?: return null
    if (error.isNothingType || symbol.modality == KaSymbolModality.SEALED || isSealedLeaf(symbol, error)) return null
    return symbol.name.asString()
}

private fun KaSession.isSealedLeaf(symbol: KaNamedClassSymbol, type: KaType): Boolean =
    symbol.modality == KaSymbolModality.FINAL &&
        type.allSupertypes.any { parent ->
            ((parent as? KaClassType)?.symbol as? KaNamedClassSymbol)?.modality == KaSymbolModality.SEALED
        }
