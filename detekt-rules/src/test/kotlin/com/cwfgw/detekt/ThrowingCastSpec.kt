package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain

private fun messagesIn(code: String): List<String> =
    ThrowingCast(Config.empty).lint(code.trimIndent()).map { finding -> finding.message }

class ThrowingCastSpec :
    FunSpec({
        test("as is reported even where it can succeed") {
            messagesIn("fun probe(value: Any) = value as String").single() shouldContain
                "use `as?` with explicit null handling"
        }

        test("as?, a smart cast and an import alias pass") {
            messagesIn(
                """
                import kotlin.collections.List as Items

                fun safe(value: Any): String? = value as? String
                fun smart(value: Any): Int = if (value is String) value.length else 0
                fun aliased(items: Items<Int>) = items.size
                """,
            ).shouldBeEmpty()
        }

        test("a suppression silences it") {
            messagesIn(
                """
                @Suppress("ThrowingCast") // The branch above proved it.
                fun probe(value: Any) = value as String
                """,
            ).shouldBeEmpty()
        }
    })
