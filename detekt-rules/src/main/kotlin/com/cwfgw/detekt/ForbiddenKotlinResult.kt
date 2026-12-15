package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtTypeReference

/**
 * Resolved, never spelled: `com.cwfgw.result.Result` is a different class. `kotlin.Result` is
 * `Throwable`-bound, so it cannot carry a sealed error.
 */
public class ForbiddenKotlinResult(
    config: Config,
) : Rule(config, KOTLIN_RESULT_REPLACEMENT),
    RequiresAnalysisApi {
    override fun visitTypeReference(typeReference: KtTypeReference) {
        super.visitTypeReference(typeReference)
        if (!typeReference.isKotlinResult()) return
        report(Finding(Entity.from(typeReference), KOTLIN_RESULT_REPLACEMENT))
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (!expression.callsKotlinResult()) return
        report(Finding(Entity.from(expression), KOTLIN_RESULT_REPLACEMENT))
    }
}

internal const val KOTLIN_RESULT_REPLACEMENT: String =
    "Return com.cwfgw.result.Result<T, E> with a sealed error, or T? when the only failure is absence."

private fun KtTypeReference.isKotlinResult(): Boolean =
    analyze(this) {
        classIdOf(type) == KOTLIN_RESULT
    }

@OptIn(KaExperimentalApi::class)
private fun KtCallExpression.callsKotlinResult(): Boolean =
    analyze(this) {
        val callable = resolveSymbol()?.callableId?.asSingleFqName()?.asString() ?: return@analyze false
        callable == KOTLIN_RESULT || callable.startsWith("$KOTLIN_RESULT.")
    }

private fun KaSession.classIdOf(type: KaType): String? {
    val expanded =
        when (val fullyExpanded = type.fullyExpandedType) {
            is KaFlexibleType -> fullyExpanded.lowerBound.fullyExpandedType
            is KaDefinitelyNotNullType -> fullyExpanded.original.fullyExpandedType
            else -> fullyExpanded
        }
    return (expanded as? KaClassType)?.classId?.asSingleFqName()?.asString()
}

private const val KOTLIN_RESULT: String = "kotlin.Result"
