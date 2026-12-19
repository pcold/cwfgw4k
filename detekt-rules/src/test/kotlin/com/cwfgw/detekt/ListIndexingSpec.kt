package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private fun messagesIn(code: String): List<String> =
    ListIndexing(Config.empty)
        .lintWithContext(messageEnvironment, code.trimIndent())
        .map { finding -> finding.message }

class ListIndexingSpec :
    FunSpec({
        test("indexing a list is reported, whatever kind of list it is declared as") {
            messagesIn("fun probe(items: List<Int>) = items[0]").single() shouldContain
                "`items[0]` throws past the end of the list; use getOrNull"
            messagesIn("fun probe(items: MutableList<Int>) = items[0]") shouldHaveSize 1
            messagesIn("fun probe() = \"a b\".split(' ')[1]") shouldHaveSize 1
        }

        test("a map, an array, a string and getOrNull pass") {
            messagesIn(
                """
                fun map(items: Map<Int, Int>) = items[0]
                fun array(items: Array<Int>) = items[0]
                fun string(text: String) = text[0]
                fun checked(items: List<Int>) = items.getOrNull(0)
                """,
            ).shouldBeEmpty()
        }

        test("a suppression where the size is proven silences it") {
            messagesIn(
                """
                @Suppress("ListIndexing") // Two elements, written on the same line.
                fun probe() = listOf(1, 2)[1]
                """,
            ).shouldBeEmpty()
        }
    })
