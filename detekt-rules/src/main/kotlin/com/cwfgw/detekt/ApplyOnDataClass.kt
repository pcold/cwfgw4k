package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.psi.KtCallExpression

/**
 * A member named `apply` is a different function, and so is `apply` whose receiver is not a data
 * class. Both stay. `copy()` is a different object, so an `apply` that mutates a shared instance
 * other holders must still observe is a different edit.
 */
public class ApplyOnDataClass(
    config: Config,
) : Rule(config, "A data class is varied with copy(), not configured with apply."),
    RequiresAnalysisApi {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (!analyze(expression) { configuresDataClass(expression) }) return
        report(Finding(Entity.from(expression), "`apply` on a data class; use copy() with named arguments"))
    }
}

/** `apply` returns its receiver, so the call's own type is the receiver's, written or implicit. */
private fun KaSession.configuresDataClass(expression: KtCallExpression): Boolean {
    if (resolvedCallableName(expression) != "kotlin.apply") return false
    val receiver = expression.expressionType?.let { type -> normalized(type) } as? KaClassType
    return (receiver?.symbol as? KaNamedClassSymbol)?.isData == true
}
