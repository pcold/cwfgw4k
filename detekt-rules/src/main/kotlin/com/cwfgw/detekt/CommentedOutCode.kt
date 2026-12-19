package com.cwfgw.detekt

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiWhiteSpace
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.nextLeaf
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.psi.psiUtil.prevLeaf
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * Parsing alone proves nothing: one word is an expression, three are an infix call and "class action" declares a
 * class. So the text must also hold a mark that only code has.
 */
public class CommentedOutCode(
    config: Config,
) : Rule(config, "Code is deleted, not commented out.") {
    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val parser = KtPsiFactory(file.project, markGenerated = false)
        val lineRuns = file.lineCommentRuns().filter { run -> parser.endsInCode(run.lines) }.map { run -> run.start }
        val blocks = file.blockComments().filter { block -> parser.endsInCode(block.uncommentedLines()) }
        (lineRuns + blocks).forEach { comment ->
            report(Finding(Entity.from(comment), "commented-out code; delete it, git keeps the old version"))
        }
    }
}

private fun KtFile.blockComments(): List<PsiComment> =
    collectDescendantsOfType<PsiComment> { comment -> comment.tokenType == KtTokens.BLOCK_COMMENT }

private fun PsiComment.uncommentedLines(): List<String> = text.removeSurrounding("/*", "*/").lines()

/** Tried from each line down, as a note such as "Disabled until the lookup returns:" often heads the code. */
private fun KtPsiFactory.endsInCode(lines: List<String>): Boolean =
    lines.indices.any { first -> readsAsCode(lines.drop(first).joinToString("\n")) }

private fun KtPsiFactory.readsAsCode(text: String): Boolean =
    PLACES_CODE_STANDS.any { (before, after) ->
        val file = createFile(before + text + after)
        val span = before.length until before.length + text.length
        !file.anyDescendantOfType<PsiErrorElement>() &&
            file.anyDescendantOfType<PsiElement> { element ->
                element.startOffset in span && element.isCodeSignal() && !element.isInSentence()
            }
    }

/** A declaration, a statement, an argument and a link of a call chain each parse only in their own place. */
private val PLACES_CODE_STANDS: List<Pair<String, String>> =
    listOf("" to "", "fun body() {\n" to "\n}", "val call = call(\n" to "\n)", "val chain = chain\n" to "")

/** "Rejected by validate()" is an infix call on a bare word. `x shouldBe y()` reads the same, and is let go with it. */
private fun PsiElement.isInSentence(): Boolean =
    parents.filterIsInstance<KtBinaryExpression>()
        .any { binary -> binary.isInfixCall() && binary.leftmost() is KtNameReferenceExpression }

private fun KtExpression.leftmost(): KtExpression =
    generateSequence(this) { expression -> (expression as? KtBinaryExpression)?.left }.last()

private fun KtBinaryExpression.isInfixCall(): Boolean = operationToken == KtTokens.IDENTIFIER

/** A parenthesis opening an aside and a full stop both have a space on the side where a call has none. */
private fun PsiElement.isCodeSignal(): Boolean =
    when {
        this is KtImportDirective -> importedFqName?.parent()?.isRoot == false
        this is KtIfExpression -> true
        node.elementType == KtTokens.LPAR -> prevLeaf() !is PsiWhiteSpace
        node.elementType == KtTokens.DOT -> nextLeaf() !is PsiWhiteSpace
        else -> node.elementType in CODE_TOKENS
    }

private val CODE_TOKENS =
    KtTokens.ALL_ASSIGNMENTS.types.toSet() + KtTokens.LBRACE + KtTokens.COLON + KtTokens.SAFE_ACCESS
