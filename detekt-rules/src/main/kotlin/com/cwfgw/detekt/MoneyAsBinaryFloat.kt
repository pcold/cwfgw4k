package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtDeclarationWithReturnType
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/** Fires when a camel or snake segment is in [MONEY_NAME_TOKENS], and only on a named declaration. */
public class MoneyAsBinaryFloat(
    config: Config,
) : Rule(config, "Money is BigDecimal or NUMERIC, never a binary float."),
    RequiresAnalysisApi {
    override fun visitNamedDeclaration(declaration: KtNamedDeclaration) {
        super.visitNamedDeclaration(declaration)
        val holder = moneyHolder(declaration) ?: return
        val name = holder.name ?: return
        if (!namesMoney(name)) return
        val kind = analyze(holder) { binaryFloatKind(holder.returnType) } ?: return
        report(Finding(Entity.atName(declaration), "`$name` is $kind; money is BigDecimal"))
    }
}

private fun moneyHolder(declaration: KtNamedDeclaration): KtDeclarationWithReturnType? =
    when (declaration) {
        is KtProperty -> declaration
        is KtParameter -> declaration
        is KtNamedFunction -> declaration
        is KtDestructuringDeclarationEntry -> declaration
        else -> null
    }

private fun namesMoney(name: String): Boolean = nameTokens(name).any { token -> token in MONEY_NAME_TOKENS }

private fun KaSession.binaryFloatKind(type: KaType): String? {
    val expanded = normalized(type)
    val classType = expanded as? KaClassType ?: return null
    val kind =
        when (classType.qualifiedName()) {
            "kotlin.Double" -> "Double"
            "kotlin.Float" -> "Float"
            else -> return null
        }
    return if (expanded.isMarkedNullable) "$kind?" else kind
}

private fun nameTokens(name: String): List<String> {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    name.forEach { char ->
        val split = char == '_' || (current.isNotEmpty() && char.isUpperCase() && current.last().isLowerCase())
        if (split && current.isNotEmpty()) {
            tokens += current.toString()
            current.clear()
        }
        if (char != '_') current.append(char)
    }
    if (current.isNotEmpty()) tokens += current.toString()
    return tokens.map { token -> token.lowercase() }
}
