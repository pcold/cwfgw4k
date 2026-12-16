package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * A lambda that is nothing but the `return`, as in `getOrElse { return Result.Err(it) }`, passes: leaving the
 * function is all it does, so the return is the deliberate point.
 */
public class NonLocalReturn(
    config: Config,
) : Rule(config, "An unlabeled `return` inside a lambda leaves the enclosing function, not the lambda.") {
    override fun visitReturnExpression(expression: KtReturnExpression) {
        super.visitReturnExpression(expression)
        if (expression.getTargetLabel() != null) return
        val lambda = expression.getStrictParentOfType<KtDeclarationWithBody>() as? KtFunctionLiteral ?: return
        if (lambda.bodyExpression?.statements?.singleOrNull() === expression) return
        report(
            Finding(
                Entity.from(expression),
                "this `return` leaves the enclosing function from inside a lambda; use `return@label`, or " +
                    "return from outside the lambda",
            ),
        )
    }
}
