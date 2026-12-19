package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression

/**
 * `require` and `check` pass, as their Boolean is the claim itself and not a flag. So does a Java callee or a
 * function-typed value, where Kotlin has no parameter name to write.
 */
public class PositionalBoolean(
    config: Config,
) : Rule(config, "A Boolean argument is passed by name."),
    RequiresAnalysisApi {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        expression.valueArguments
            .filterNot { argument -> argument.isNamed() }
            .mapNotNull { argument -> argument.getArgumentExpression() }
            .forEach { argument ->
                val name = analyze(expression) { booleanParameterName(expression, argument) }
                if (name != null) {
                    report(Finding(Entity.from(argument), "a positional Boolean; pass it as `$name = …`"))
                }
            }
    }
}

private fun KaSession.booleanParameterName(expression: KtCallExpression, argument: KtExpression): String? {
    val call = expression.resolveToCall()?.singleFunctionCallOrNull() ?: return null
    val parameter = call.valueArgumentMapping[argument]?.symbol ?: return null
    if (!parameter.returnType.isBooleanType || !call.symbol.hasStableParameterNames) return null
    return parameter.name.asString().takeIf { resolvedCallableName(expression) !in CONTRACT_CHECKS }
}

/** `callableId.asSingleFqName` for `require` and `check`. No other stdlib function is in this set. */
private val CONTRACT_CHECKS: Set<String> = setOf("kotlin.require", "kotlin.check")
