package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly

private fun messagesIn(code: String): List<String> =
    MoneyAsBinaryFloat(Config.empty)
        .lintWithContext(messageEnvironment, code.trimIndent())
        .map { finding -> finding.message }
        .sorted()

class MoneyAsBinaryFloatSpec :
    FunSpec({
        test("a money name copied from a Double is a binary float") {
            messagesIn(
                """
                val basePrice: Double = 1.0
                val price = basePrice
                val ratio = 1.0
                val premium = ratio
                val orderPrice = ratio
                """,
            ) shouldContainExactly
                listOf(
                    "`basePrice` is Double; money is BigDecimal",
                    "`orderPrice` is Double; money is BigDecimal",
                    "`premium` is Double; money is BigDecimal",
                    "`price` is Double; money is BigDecimal",
                )
        }

        test("a money name inferred from a call is a binary float") {
            messagesIn(
                """
                fun compute(): Double = 1.0
                val fee = compute()
                fun quotedFee() = 1.0
                """,
            ) shouldContainExactly
                listOf(
                    "`fee` is Double; money is BigDecimal",
                    "`quotedFee` is Double; money is BigDecimal",
                )
        }

        test("a destructured money Double or Float is a binary float") {
            messagesIn(
                """
                fun unpack() {
                    val (fee, code) = 1.0 to "a"
                    val (amount, label) = 1.0f to "b"
                    for ((premium, tag) in listOf(1.0 to "c")) {
                    }
                    val (note, price) = "d" to 1.0
                    listOf(1.0 to "e").forEach { (allocation, kind) -> }
                }
                """,
            ) shouldContainExactly
                listOf(
                    "`allocation` is Double; money is BigDecimal",
                    "`amount` is Float; money is BigDecimal",
                    "`fee` is Double; money is BigDecimal",
                    "`premium` is Double; money is BigDecimal",
                    "`price` is Double; money is BigDecimal",
                )
        }

        test("a declared money Double, Float, or float literal is a binary float") {
            messagesIn(
                """
                val premium: Double = 1.0
                val amount: Float = 1.0f
                val contribution = 1.0
                var money = 1.0f
                class Invoice(val allocation: Double)
                internal fun quotedPrice(price: Double): Double = price
                """,
            ) shouldContainExactly
                listOf(
                    "`allocation` is Double; money is BigDecimal",
                    "`amount` is Float; money is BigDecimal",
                    "`contribution` is Double; money is BigDecimal",
                    "`money` is Float; money is BigDecimal",
                    "`premium` is Double; money is BigDecimal",
                    "`price` is Double; money is BigDecimal",
                    "`quotedPrice` is Double; money is BigDecimal",
                )
        }

        test("a nullable or aliased money Double is a binary float") {
            messagesIn(
                """
                typealias Premium = Double
                val price: Double? = null
                val premium: Premium = 1.0
                """,
            ) shouldContainExactly
                listOf(
                    "`premium` is Double; money is BigDecimal",
                    "`price` is Double?; money is BigDecimal",
                )
        }

        test("a latency Double is not money") {
            messagesIn(
                """
                val latencySeconds: Double = 1.0
                const val MILLIS_PER_SECOND: Double = 1000.0
                val NANOS_PER_MILLI: Double = 1_000_000.0
                val ratio: Double = 1.0
                fun park(latencySeconds: Double): Int = 0
                fun unpack() {
                    val (latencySeconds, unit) = 1.0 to "s"
                }
                """,
            ).shouldBeEmpty()
        }

        test("a money name that is not a binary float is left alone") {
            messagesIn(
                """
                val amount: java.math.BigDecimal = java.math.BigDecimal.ZERO
                val price = 1
                val fee: List<Double> = listOf(1.0)
                val allocation: () -> Double = { 1.0 }
                class Money
                fun contribution() = 1
                fun unpack() {
                    val (fee, code) = "a" to 1
                }
                """,
            ).shouldBeEmpty()
        }

        test("a suppression silences it") {
            messagesIn("@Suppress(\"MoneyAsBinaryFloat\")\nval price = 1.0").shouldBeEmpty()
        }
    })
