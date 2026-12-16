package com.cwfgw.detekt

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.nextLeaf
import org.jetbrains.kotlin.psi.psiUtil.prevLeaf

/** `//` comments on consecutive lines. [lines] holds the text of each, [start]'s included, without its slashes. */
internal data class LineCommentRun(
    val start: PsiComment,
    val lines: List<String>,
)

/**
 * A comment trailing code belongs to that line and joins no run, which also keeps the reason on a `@Suppress` out
 * of the rules that read these.
 */
internal fun KtFile.lineCommentRuns(): List<LineCommentRun> =
    collectDescendantsOfType<PsiComment> { comment -> comment.startsItsLine() }
        .filterNot { comment -> comment.commentAbove()?.startsItsLine() == true }
        .map { start ->
            val run = generateSequence(start) { comment -> comment.commentBelow() }
            LineCommentRun(start, run.map { comment -> comment.text.removePrefix("//") }.toList())
        }

private fun PsiComment.commentAbove(): PsiComment? = adjacentComment { leaf -> leaf.prevLeaf(skipEmptyElements = true) }

private fun PsiComment.commentBelow(): PsiComment? = adjacentComment { leaf -> leaf.nextLeaf(skipEmptyElements = true) }

private fun PsiComment.startsItsLine(): Boolean {
    if (tokenType != KtTokens.EOL_COMMENT) return false
    val before = prevLeaf(skipEmptyElements = true) ?: return true
    return before is PsiWhiteSpace && before.textContains('\n')
}

private fun PsiComment.adjacentComment(step: (PsiElement) -> PsiElement?): PsiComment? {
    val gap = step(this) as? PsiWhiteSpace ?: return null
    if (gap.text.count { char -> char == '\n' } != 1) return null
    return (step(gap) as? PsiComment)?.takeIf { comment -> comment.tokenType == KtTokens.EOL_COMMENT }
}
