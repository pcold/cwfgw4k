package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

private fun messagesIn(code: String): List<String> =
    ForbiddenKotlinResult(Config.empty)
        .lintWithContext(messageEnvironment, code.trimIndent())
        .map { finding -> finding.message }

class ForbiddenKotlinResultSpec :
    FunSpec({
        test("kotlin.Result as a type or a factory is reported, and the message names the replacement") {
            val messages =
                messagesIn(
                    """
                    package fixture

                    fun parsed(): kotlin.Result<Int> = kotlin.Result.success(1)
                    """,
                )

            messages.size shouldBe 2
            messages.distinct().single() shouldBe KOTLIN_RESULT_REPLACEMENT
        }

        test("an imported kotlin.Result is the same class") {
            val messages =
                messagesIn(
                    """
                    package fixture

                    import kotlin.Result

                    fun parsed(value: Result<Int>): Result<Int> = Result.success(value.getOrThrow())
                    """,
                )

            messages.size shouldBe 3
            messages.distinct().single() shouldBe KOTLIN_RESULT_REPLACEMENT
        }

        test("this repo's Result and a function named Result are not kotlin.Result") {
            messagesIn(
                """
                package fixture

                sealed interface Result<out T, out E> {
                    data class Ok<T>(val value: T) : Result<T, Nothing>
                }

                fun ours(): Result<Int, String> = Result.Ok(1)

                fun local(): Int {
                    fun Result(): Int = 1
                    return Result()
                }
                """,
            ).shouldBeEmpty()
        }

        test("a comment that names kotlin.Result is not a use") {
            messagesIn(
                """
                package fixture

                // kotlin.Result is Throwable-bound; this function does not return it.
                fun plain(): Int = 1
                """,
            ).shouldBeEmpty()
        }
    })
