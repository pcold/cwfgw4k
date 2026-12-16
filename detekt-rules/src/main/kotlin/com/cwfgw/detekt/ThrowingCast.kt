package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS

/** Every `as`, where detekt's `UnsafeCast` reports only a cast that can never succeed. */
public class ThrowingCast(
    config: Config,
) : Rule(config, "Production code casts with `as?` and handles the null.") {
    override fun visitBinaryWithTypeRHSExpression(expression: KtBinaryExpressionWithTypeRHS) {
        super.visitBinaryWithTypeRHSExpression(expression)
        if (expression.operationReference.getReferencedNameElementType() != KtTokens.AS_KEYWORD) return
        report(
            Finding(
                Entity.from(expression),
                "`as` throws on a mismatch; use `as?` with explicit null handling, or restructure to avoid the cast",
            ),
        )
    }
}
