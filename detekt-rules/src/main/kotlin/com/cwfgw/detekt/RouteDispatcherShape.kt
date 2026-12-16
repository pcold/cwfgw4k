package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Inside `routing { }` a `route(prefix) { }` and an `if` around a mount are looked through. A handler is looked
 * up in its own file, the only place a private top-level function can be called from.
 */
public class RouteDispatcherShape(
    config: Config,
) : Rule(config, "Routing mounts xxxRoutes() functions, and each of those is one line per verb.") {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeName() != "routing") return
        expression.lambdaStatements().flatMap { statement -> statement.unmounted() }.forEach { statement ->
            report(Finding(Entity.from(statement), INLINE_ROUTE))
        }
    }

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        if (function.receiverTypeReference?.text != "Route" || function.name?.endsWith("Routes") != true) return
        val handlers = function.handlerNamesInFile()
        function
            .collectDescendantsOfType<KtCallExpression> { call ->
                call.calleeName() in VERBS && call.lambdaArguments.isNotEmpty()
            }.filterNot { call -> call.lambdaStatements().singleOrNull()?.calleeName() in handlers }
            .forEach { call -> report(Finding(Entity.from(call), INLINE_HANDLER)) }
    }
}

private val VERBS = setOf("get", "post", "put", "patch", "delete", "head", "options")

private const val INLINE_ROUTE =
    "routing { } holds only xxxRoutes(...) calls; move this into a `fun Route.xxxRoutes()` beside its domain"

private const val INLINE_HANDLER =
    "this verb's body must be one call to a private `RoutingContext` function: the dispatcher reads as the " +
        "domain's table of contents, a failing test names the handler, and ThrowsCount counts a nested lambda's " +
        "throws against the whole dispatcher"

private fun KtExpression.calleeName(): String? = (this as? KtCallExpression)?.calleeExpression?.text

private fun KtCallExpression.lambdaStatements(): List<KtExpression> =
    lambdaArguments.firstOrNull()?.getLambdaExpression()?.bodyExpression?.statements.orEmpty()

private fun KtExpression.unmounted(): List<KtExpression> =
    when {
        mountedName()?.endsWith("Routes") == true -> emptyList()
        this is KtCallExpression && calleeName() == "route" -> lambdaStatements().flatMap { it.unmounted() }
        this is KtIfExpression && `else` == null -> then?.unmounted().orEmpty()
        this is KtBlockExpression -> statements.flatMap { it.unmounted() }
        else -> listOf(this)
    }

/** A mount held as a nullable value is spelled `support.devRoutes?.invoke(this)`. */
private fun KtExpression.mountedName(): String? =
    when {
        this is KtQualifiedExpression && selectorExpression?.calleeName() == "invoke" ->
            receiverExpression.text.substringAfterLast('.')
        else -> calleeName()
    }

private fun KtNamedFunction.handlerNamesInFile(): Set<String> =
    containingKtFile.declarations
        .filterIsInstance<KtNamedFunction>()
        .filter { it.hasModifier(KtTokens.PRIVATE_KEYWORD) && it.receiverTypeReference?.text == "RoutingContext" }
        .mapNotNull { handler -> handler.name }
        .toSet()
