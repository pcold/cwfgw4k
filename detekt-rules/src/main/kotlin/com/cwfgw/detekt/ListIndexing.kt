package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtArrayAccessExpression

/** Reads the receiver's type, so a map or an array indexed the same way is left alone. */
public class ListIndexing(
    config: Config,
) : Rule(config, "A list is not indexed without a bounds check."),
    RequiresAnalysisApi {
    override fun visitArrayAccessExpression(expression: KtArrayAccessExpression) {
        super.visitArrayAccessExpression(expression)
        val receiver = expression.arrayExpression ?: return
        if (!analyze(expression) { receiver.expressionType?.isSubtypeOf(LIST) == true }) return
        report(
            Finding(
                Entity.from(expression),
                "`${expression.text}` throws past the end of the list; use getOrNull, or suppress it where the " +
                    "size is proven",
            ),
        )
    }
}

private val LIST = ClassId.fromString("kotlin/collections/List")
