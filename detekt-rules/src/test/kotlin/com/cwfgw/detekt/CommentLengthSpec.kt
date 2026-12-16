package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun findingsIn(code: String): List<Finding> = CommentLength(Config.empty).lint(code)

private fun run(lines: Int): String = (1..lines).joinToString("\n") { index -> "// line $index" }

class CommentLengthSpec :
    FunSpec({
        test("the budget is three lines") {
            MAX_COMMENT_LINES shouldBe 3
        }

        test("a run at the budget passes and one line over is reported once, at its first line") {
            findingsIn("${run(3)}\nfun probe() = Unit").shouldBeEmpty()
            val finding = findingsIn("package probe\n\n${run(5)}\nfun probe() = Unit").single()
            finding.message shouldContain "runs to 5 lines"
            finding.entity.location.source.line shouldBe 3
        }

        test("a bare `//` is not counted and does not split the run") {
            findingsIn("// a\n//\n// b\n//\n// c\nfun probe() = Unit").shouldBeEmpty()
            findingsIn("// a\n// b\n//\n// c\n// d\nfun probe() = Unit") shouldHaveSize 1
        }

        test("a blank line or a line of code splits the run") {
            findingsIn("${run(2)}\n\n${run(2)}\nfun probe() = Unit").shouldBeEmpty()
            findingsIn("${run(2)}\nval first = 1\n${run(2)}\nval second = 2").shouldBeEmpty()
        }

        test("a run is found inside a body, an argument list and at the end of a block") {
            findingsIn(
                """
                fun probe() {
                    ${run(4).prependIndent(" ")}
                    listOf(
                        ${run(4).prependIndent(" ")}
                        1,
                    )
                    ${run(4).prependIndent(" ")}
                }
                """,
            ) shouldHaveSize 3
        }

        test("comments trailing code are not a run, and neither start nor lengthen one") {
            findingsIn("val a = 1 // a\nval b = 2 // b\nval c = 3 // c\nval d = 4 // d").shouldBeEmpty()
            findingsIn("val a = 1 // a\n${run(3)}\nval b = 2").shouldBeEmpty()
        }

        test("a block comment and a KDoc are not line comments") {
            findingsIn("/*\n a\n b\n c\n d\n */\n/**\n * a\n * b\n * c\n * d\n */\nfun probe() = Unit").shouldBeEmpty()
        }

        test("a reasoned waiver on the declaration under the comment, or around it, silences it") {
            val waiver = "@Suppress(\"CommentLength\") // Four constraints, each one a caller has broken."
            findingsIn("${run(4)}\n$waiver\nfun probe() = Unit").shouldBeEmpty()
            findingsIn("$waiver\nfun probe() {\n${run(4)}\nprintln()\n}").shouldBeEmpty()
        }

        test("a waiver without a reason is itself the finding") {
            findingsIn("${run(4)}\n@Suppress(\"CommentLength\")\nfun probe() = Unit").single().message shouldContain
                "a @Suppress of CommentLength needs its reason"
        }
    })
