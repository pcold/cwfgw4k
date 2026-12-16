package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/** Lexical only: a function called from the lambda that opens its own transaction is not seen. */
public class TransactorInWithContext(
    config: Config,
) : Rule(config, "JDBC runs where the Transactor confines it, not under a call-site withContext."),
    RequiresAnalysisApi {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.callableName()?.startsWith("com.cwfgw.db.Transactor.") != true) return
        val switchesDispatcher =
            expression.parents
                .filterIsInstance<KtLambdaExpression>()
                .mapNotNull { lambda -> lambda.getStrictParentOfType<KtCallExpression>() }
                .any { call -> call.callableName() == "kotlinx.coroutines.withContext" }
        if (!switchesDispatcher) return
        report(
            Finding(
                Entity.from(expression),
                "a Transactor call inside withContext; drop the withContext, because the Transactor already " +
                    "confines JDBC to the dispatcher its DispatcherStrategy names",
            ),
        )
    }
}

private fun KtCallExpression.callableName(): String? = analyze(this) { resolvedCallableName(this@callableName) }
