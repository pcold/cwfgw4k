package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Counted from the outermost `if`. An `else` that is itself an `if` is that same chain and is not
 * reported again. Two branches, including a plain if/else, stay an if.
 */
public class ElseIfChain(
    config: Config,
) : Rule(config, "Multi-branch logic is a `when` expression.") {
    override fun visitIfExpression(expression: KtIfExpression) {
        super.visitIfExpression(expression)
        if (expression.getStrictParentOfType<KtIfExpression>()?.`else` === expression) return
        val links = generateSequence(expression) { link -> link.`else` as? KtIfExpression }.toList()
        val branches = links.size + if (links.last().`else` == null) 0 else 1
        if (branches <= MAX_IF_BRANCHES) return
        report(Finding(Entity.from(expression), "an if / else if chain of $branches branches; use `when`"))
    }
}

private const val MAX_IF_BRANCHES = 2
