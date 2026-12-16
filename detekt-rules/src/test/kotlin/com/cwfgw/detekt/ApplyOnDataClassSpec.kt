package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain

private val DECLARATIONS =
    """
    data class Row(val id: Int)
    class Builder { fun add(id: Int) = Unit }
    class Patch { fun apply(row: Row) = row }
    """.trimIndent()

private fun messagesIn(code: String): List<String> =
    ApplyOnDataClass(Config.empty)
        .lintWithContext(messageEnvironment, "$DECLARATIONS\n$code")
        .map { finding -> finding.message }

class ApplyOnDataClassSpec :
    FunSpec({
        test("apply on a data class is reported, whether its receiver is a value, a construction or implicit") {
            listOf(
                "fun probe(row: Row) = row.apply { println(id) }",
                "fun probe() = Row(1).apply { println(id) }",
                "fun probe(row: Row?) = row?.apply { println(id) }",
                "fun Row.probe() = apply { println(id) }",
            ).forEach { code -> messagesIn(code).single() shouldContain "use copy() with named arguments" }
        }

        test("apply on a builder, also on a data class, and a member called apply pass") {
            messagesIn("fun probe() = Builder().apply { add(1) }").shouldBeEmpty()
            messagesIn("fun probe(row: Row) = row.also { println(it) }").shouldBeEmpty()
            messagesIn("fun probe(patch: Patch) = patch.apply(Row(1))").shouldBeEmpty()
        }
    })
