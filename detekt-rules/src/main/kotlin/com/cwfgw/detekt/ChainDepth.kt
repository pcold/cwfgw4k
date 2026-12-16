package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression

/** Counts along one receiver chain; a chain inside an argument or a lambda is counted on its own. */
public class ChainDepth(
    config: Config,
) : Rule(config, "A chain has at most $MAX_LINKS `?.` operators and at most $MAX_LINKS scope functions in a row.") {
    override fun visitQualifiedExpression(expression: KtQualifiedExpression) {
        super.visitQualifiedExpression(expression)
        if ((expression.parent as? KtQualifiedExpression)?.receiverExpression === expression) return
        val links = expression.links()
        val safeCalls = links.count { link -> link is KtSafeQualifiedExpression }
        if (safeCalls > MAX_LINKS) {
            report(Finding(Entity.from(expression), "$safeCalls `?.` operators in one expression; extract a named val"))
        }
        val scopeFunctions = longestScopeFunctionRun(links)
        if (scopeFunctions > MAX_LINKS) {
            report(Finding(Entity.from(expression), "$scopeFunctions scope functions in a row; extract a named val"))
        }
    }
}

private const val MAX_LINKS = 3

private val HEAD_SCOPE_FUNCTIONS = setOf("with", "run")

/** `with` is absent because it takes its subject as an argument, so `registry.with(...)` is some other function. */
private val SCOPE_FUNCTIONS = setOf("let", "also", "run", "apply")

private fun KtQualifiedExpression.links(): List<KtQualifiedExpression> =
    generateSequence(this) { link -> link.receiverExpression as? KtQualifiedExpression }.toList().asReversed()

private fun longestScopeFunctionRun(links: List<KtQualifiedExpression>): Int {
    val startsScoped = links.firstOrNull()?.receiverExpression.isCallTo(HEAD_SCOPE_FUNCTIONS)
    return links
        .map { link -> link.selectorExpression.isCallTo(SCOPE_FUNCTIONS) }
        .runningFold(if (startsScoped) 1 else 0) { run, isScopeFunction -> if (isScopeFunction) run + 1 else 0 }
        .max()
}

/** An argument is required so that `Runnable.run()` does not count. */
private fun KtExpression?.isCallTo(names: Set<String>): Boolean =
    this is KtCallExpression && calleeExpression?.text in names && valueArguments.isNotEmpty()
