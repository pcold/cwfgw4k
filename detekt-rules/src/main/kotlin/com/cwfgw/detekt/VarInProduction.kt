package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Location
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/** Wider than detekt's `VarCouldBeVal`: a `var` that is reassigned is reported too, until a waiver says why. */
public class VarInProduction(
    config: Config,
) : Rule(config, "A `var` in production code carries its justification.") {
    override fun visitProperty(property: KtProperty) {
        super.visitProperty(property)
        if (property.isVar) reportVar(property)
    }

    override fun visitParameter(parameter: KtParameter) {
        super.visitParameter(parameter)
        if (parameter.isMutable) reportVar(parameter)
    }

    override fun visitDestructuringDeclaration(destructuringDeclaration: KtDestructuringDeclaration) {
        super.visitDestructuringDeclaration(destructuringDeclaration)
        if (destructuringDeclaration.isVar) reportVar(destructuringDeclaration)
    }

    override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry) {
        super.visitAnnotationEntry(annotationEntry)
        if (!annotationEntry.suppresses(ruleName.value) || annotationEntry.hasTrailingReason()) return
        report(
            Finding(
                Entity(
                    signature = Entity.from(annotationEntry).signature,
                    location = Location.from(annotationEntry),
                    ktElement = annotationEntry.containingKtFile,
                ),
                "a @Suppress of ${ruleName.value} needs its reason in a `//` comment trailing it on its line",
            ),
        )
    }

    private fun reportVar(declaration: KtDeclaration) {
        report(
            Finding(
                Entity.from(declaration),
                "`var` in production code; use a `val`, or say why it must be reassigned in a reasoned @Suppress",
            ),
        )
    }
}

private val SUPPRESS_ANNOTATIONS = setOf("Suppress", "SuppressWarnings", "kotlin.Suppress")

private val RULE_ID_PREFIX = Regex("^(detekt|${CwfgwRuleSetProvider.RULE_SET_ID})[.:]")

private fun KtAnnotationEntry.suppresses(ruleId: String): Boolean =
    typeReference?.text in SUPPRESS_ANNOTATIONS &&
        valueArguments.any { argument ->
            argument.getArgumentExpression()?.text?.trim('"')?.replace(RULE_ID_PREFIX, "") == ruleId
        }

private fun KtAnnotationEntry.hasTrailingReason(): Boolean {
    val restOfLine = containingKtFile.text.substring(textRange.endOffset).substringBefore('\n').trim()
    return restOfLine.startsWith("//") && restOfLine.removePrefix("//").isNotBlank()
}
