package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Wider than detekt's `SwallowedException`: neither naming the exception `_` nor reading a field off it
 * satisfies this rule. One `throw` anywhere in the block does, as a catch may answer one case and rethrow
 * the rest.
 */
public class CaughtExceptionLogging(
    config: Config,
) : Rule(config, "A caught exception is rethrown, or logged at warn or error with the throwable attached."),
    RequiresAnalysisApi {
    override fun visitCatchSection(catchClause: KtCatchClause) {
        super.visitCatchSection(catchClause)
        val body = catchClause.catchBody ?: return
        val logCalls =
            body
                .collectDescendantsOfType<KtCallExpression> { call -> call.isDirectlyIn(catchClause) }
                .mapNotNull { call -> call.logLevel()?.let { level -> call to level } }
        logCalls.forEach { (call, level) -> inspectLogCall(call, level, catchClause.catchParameter?.name) }
        if (logCalls.isEmpty() && !body.anyDescendantOfType<KtThrowExpression> { it.isDirectlyIn(catchClause) }) {
            report(
                Finding(
                    Entity.from(catchClause),
                    "this catch swallows the exception; rethrow it, or log it at warn or error with the throwable",
                ),
            )
        }
    }

    private fun inspectLogCall(call: KtCallExpression, level: String, caught: String?) {
        if (level !in VISIBLE_LEVELS) {
            report(Finding(Entity.from(call), "a caught exception is logged at $level; log it at warn or error"))
        }
        if (!call.attaches(caught)) {
            report(Finding(Entity.from(call), "this log drops the caught exception; pass it as the throwable"))
        }
    }
}

private val VISIBLE_LEVELS = setOf("warn", "error")

private val LOG_LEVELS = VISIBLE_LEVELS + setOf("trace", "debug", "info")

/** slf4j as well as kotlin-logging: a call site may hold either. */
private val LOGGERS = listOf("io.github.oshai.kotlinlogging.KLogger.", "org.slf4j.Logger.")

private fun KtElement.isDirectlyIn(catchClause: KtCatchClause): Boolean =
    getStrictParentOfType<KtCatchClause>() === catchClause

private fun KtCallExpression.logLevel(): String? {
    val callable = analyze(this) { resolvedCallableName(this@logLevel) } ?: return null
    val logger = LOGGERS.firstOrNull { prefix -> callable.startsWith(prefix) } ?: return null
    return callable.removePrefix(logger).removePrefix("at").lowercase().takeIf { level -> level in LOG_LEVELS }
}

/** Handed over whole, or set as an event builder's `cause`: a message reading `e.message` loses the stack. */
private fun KtCallExpression.attaches(caught: String?): Boolean =
    valueArguments.any { argument -> argument.getArgumentExpression().isReferenceTo(caught) } ||
        anyDescendantOfType<KtBinaryExpression> { assignment ->
            assignment.left?.text == "cause" && assignment.right.isReferenceTo(caught)
        }

private fun KtExpression?.isReferenceTo(name: String?): Boolean =
    this is KtNameReferenceExpression && getReferencedName() == name
