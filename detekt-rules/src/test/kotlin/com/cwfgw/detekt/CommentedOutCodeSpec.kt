package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private fun findingsIn(comment: String): List<Finding> =
    CommentedOutCode(Config.empty).lint("fun probe() {\n$comment\n    println()\n}")

class CommentedOutCodeSpec :
    FunSpec({
        context("code is reported") {
            withData(
                "// employees.findById(id)",
                "//employees.findById(id)",
                "// val roster = employees",
                "// lateinit var roster: Roster",
                "// total += premium",
                "// employees.map { it.id }",
                "// import java.util.UUID",
                "// fun fullName(): String =\n//     first",
                "// if (active) {\n//     enroll(employee)\n// }",
                "// class Roster(\n//     val size: Int,\n// )",
                "// @Serializable\n// private class Roster {\n//     override fun size() = 1\n// }",
                "// The old lookup\n// employees.findById(id)",
                "// roster.size shouldBe expected.size()",
                "// return roster.size",
                "// if (active) return null",
                "// status = Status.ACTIVE,",
                "// employees.findById(id),\n// plans.findById(planId),",
                "// .filter { it.active }",
                "// Disabled until the lookup returns:\n// employees.findById(id)",
                "/* employees.findById(id) */",
                "/*\n    val first = 1\n    enroll(first)\n*/",
            ) { comment ->
                findingsIn(comment).single().message shouldContain "commented-out code; delete it"
            }
        }

        context("prose that happens to parse is not reported") {
            withData(
                "// deliberate",
                "// nothing happens here",
                "// class action",
                "// object storage",
                "// import jobs",
                "// return early",
                "// shipment (active)",
                "// Rejected by validate()",
                "// Nothing is ever returned by validate()",
                "// RIGHT",
                "// WRONG",
                "// region Fixtures",
                "// endregion",
                "//",
            ) { comment -> findingsIn(comment).shouldBeEmpty() }
        }

        context("prose that names code does not parse, and is not reported") {
            withData(
                "// See findById(id) for the lookup.",
                "// Null when a = b, as the two rows are one.",
                "// The reason: the warehouse rejects it.",
                "// rows_have_one_owner. The lookup resolves the row by\n// the owner's own record.",
                "/* Wraps `java.util.UUID`, so a swap of two ids cannot compile. */",
            ) { comment -> findingsIn(comment).shouldBeEmpty() }
        }

        test("two runs are judged apart") {
            findingsIn("// a(b)\n\n// Plain prose, with a comma.\n\n// c(d)") shouldHaveSize 2
        }

        test("a reason trailing a @Suppress is not a run") {
            CommentedOutCode(Config.empty)
                .lint("@Suppress(\"unused\") // probe(id)\nfun probe(id: Int) = id // was id(1)")
                .shouldBeEmpty()
        }

        test("a suppression silences it") {
            CommentedOutCode(Config.empty)
                .lint("@Suppress(\"CommentedOutCode\")\nfun probe() {\n    // a(b)\n    println()\n}")
                .shouldBeEmpty()
        }
    })
