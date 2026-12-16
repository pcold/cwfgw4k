package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Location
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtFile

/**
 * Counts the lines that carry text, as [KDocLength] does, so a bare `//` between two paragraphs neither adds to a
 * run nor splits it. The waiver is `@Suppress("CommentLength")` with a `//` reason trailing it on its line.
 */
public class CommentLength(
    config: Config,
) : Rule(
        config,
        "A `//` comment keeps the constraint a future editor would otherwise break, in at most " +
            "$MAX_COMMENT_LINES lines.",
    ) {
    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        file.lineCommentRuns().forEach { run ->
            val lines = run.lines.count { line -> line.isNotBlank() }
            if (lines > MAX_COMMENT_LINES) {
                report(
                    Finding(
                        Entity.from(run.start),
                        "this comment runs to $lines lines of text, over the budget of $MAX_COMMENT_LINES; keep the " +
                            "constraint and cut the argument, or waive it with a reasoned @Suppress",
                    ),
                )
            }
        }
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
}

internal const val MAX_COMMENT_LINES = 3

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
