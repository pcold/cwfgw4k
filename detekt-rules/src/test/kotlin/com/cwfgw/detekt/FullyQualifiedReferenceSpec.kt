package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.string.shouldContain

private fun messagesIn(code: String): List<String> =
    FullyQualifiedReference(Config.empty)
        .lintWithContext(messageEnvironment, code.trimIndent())
        .map { finding -> finding.message }

class FullyQualifiedReferenceSpec :
    FunSpec({
        context("a reference through its package is reported once, under its short name") {
            withData(
                "fun probe() = java.util.UUID.randomUUID()",
                "fun probe() = java.util.UUID(0L, 0L)",
                "val probe: java.util.UUID? = null",
                "val probe: List<java.util.UUID> = emptyList()",
                "fun java.util.UUID.probe() = Unit",
                "val probe = java.util.UUID::class",
                "val probe = java.util.UUID::randomUUID",
                "fun probe(value: Any) = value is java.util.UUID",
            ) { code -> messagesIn(code).single() shouldContain "`UUID` is written with its package; import it" }
        }

        test("a top-level function, an annotation, a supertype and a nested class are reported") {
            messagesIn(
                """
                @kotlin.Deprecated("gone")
                class Probe : java.io.Serializable {
                    fun run(entry: java.util.Map.Entry<Int, Int>) = kotlin.collections.listOf(entry)
                }
                """,
            ).map { message -> message.substringBefore(" is ") } shouldContainExactlyInAnyOrder
                listOf("`Deprecated`", "`Serializable`", "`Map`", "`listOf`")
        }

        test("imports, the package directive, an alias and KDoc pass") {
            messagesIn(
                """
                package com.cwfgw.probe

                import java.util.Date
                import java.sql.Date as SqlDate

                /** Not [java.util.UUID], which sorts by its signed halves. */
                fun probe(date: Date, sql: SqlDate) = date.time - sql.time
                """,
            ).shouldBeEmpty()
        }

        test("a chain off a value, a class or a value named like a package passes") {
            messagesIn(
                """
                import java.util.Map

                class Holder(val util: String)

                fun probe(java: Holder, entry: Map.Entry<Int, Int>) = java.util.length + Int.MAX_VALUE + entry.key
                """,
            ).shouldBeEmpty()
        }

        test("a suppression silences it") {
            messagesIn("@Suppress(\"FullyQualifiedReference\")\nval probe: java.util.UUID? = null").shouldBeEmpty()
        }
    })
