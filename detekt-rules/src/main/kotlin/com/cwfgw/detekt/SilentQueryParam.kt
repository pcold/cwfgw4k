package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression

/** Only `queryParameters[name]?.call()` is seen, so `queryParameters.get(name)?.call()` is left alone. */
public class SilentQueryParam(
    config: Config,
) : Rule(config, "An optional query parameter is parsed through optionalQueryParam.") {
    override fun visitSafeQualifiedExpression(expression: KtSafeQualifiedExpression) {
        super.visitSafeQualifiedExpression(expression)
        val indexed = (expression.receiverExpression as? KtArrayAccessExpression)?.arrayExpression ?: return
        if (indexed.text.substringAfterLast('.') != "queryParameters") return
        if (expression.selectorExpression !is KtCallExpression) return
        report(
            Finding(
                Entity.from(expression),
                "a malformed value can read as an absent one here; use com.cwfgw.http.optionalQueryParam",
            ),
        )
    }
}
