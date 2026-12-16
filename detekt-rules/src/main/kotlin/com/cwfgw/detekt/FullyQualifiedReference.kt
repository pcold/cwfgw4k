package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtUserType

/** Resolves the qualifier, so a property or a local that shares a package's name is left alone. */
public class FullyQualifiedReference(
    config: Config,
) : Rule(config, "A type or function is referenced by its short name, through an import."),
    RequiresAnalysisApi {
    // Neither calls super: these two are where a package is meant to be spelled.
    override fun visitImportDirective(importDirective: KtImportDirective): Unit = Unit

    override fun visitPackageDirective(directive: KtPackageDirective): Unit = Unit

    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)
        reportPackageQualifier(expression, expression.receiverExpression.lastName(), expression.lastName())
    }

    override fun visitUserType(type: KtUserType) {
        super.visitUserType(type)
        reportPackageQualifier(type, type.qualifier?.referenceExpression, type.referenceExpression)
    }

    private fun reportPackageQualifier(
        reference: KtElement,
        qualifier: KtSimpleNameExpression?,
        target: KtSimpleNameExpression?,
    ) {
        if (qualifier == null || target == null) return
        if (!analyze(reference) { namesPackage(qualifier) && !namesPackage(target) }) return
        val name = target.getReferencedName()
        report(
            Finding(
                Entity.from(reference),
                "`$name` is written with its package; import it, with `import … as` where two short names collide",
            ),
        )
    }
}

private fun KtExpression.lastName(): KtSimpleNameExpression? =
    when (this) {
        is KtDotQualifiedExpression -> selectorExpression?.lastName()
        is KtCallExpression -> calleeExpression as? KtSimpleNameExpression
        else -> this as? KtSimpleNameExpression
    }

private fun KaSession.namesPackage(name: KtSimpleNameExpression): Boolean =
    name.mainReference.resolveToSymbol() is KaPackageSymbol
