package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private val RESULT_STUB =
    """
    package com.cwfgw.result

    sealed interface Result<out T, out E> {
        data class Ok<T>(val value: T) : Result<T, Nothing>
        data class Err<E>(val error: E) : Result<Nothing, E>
    }
    """.trimIndent()

private val ERRORS =
    """
    import com.cwfgw.result.Result

    sealed interface Refusal {
        data object Late : Refusal
        data class Missing(val field: String) : Refusal
    }
    open class Loose
    class Plain
    enum class Code { A }

    """.trimIndent()

private fun messagesIn(code: String): List<String> =
    SealedResultError(Config.empty)
        .lintWithContext(messageEnvironment, ERRORS + "\n" + code.trimIndent(), RESULT_STUB)
        .map { finding -> finding.message }

class SealedResultErrorSpec :
    FunSpec({
        listOf("String", "Throwable", "Loose", "Plain", "Code").forEach { error ->
            test("a Result whose error is $error is reported") {
                messagesIn("fun probe(): Result<Int, $error> = TODO()").single() shouldContain
                    "`$error` is not a sealed error hierarchy"
            }
        }

        test("a final class under an open subclass of a sealed type is reported") {
            messagesIn(
                """
                sealed interface Closed
                open class Opened : Closed
                class Leaf : Opened()
                fun probe(): Result<Int, Leaf> = TODO()
                """,
            ).single() shouldContain "`Leaf` is not a sealed error hierarchy"
        }

        test("a final leaf of a nested sealed type passes") {
            messagesIn(
                """
                sealed interface Closed
                sealed interface Nested : Closed
                data object Leaf : Nested
                fun probe(): Result<Int, Leaf> = TODO()
                """,
            ).shouldBeEmpty()
        }

        test("a sealed error, one of its final leaves, Nothing and a type parameter all pass") {
            messagesIn(
                """
                fun sealed(): Result<Int, Refusal> = TODO()
                fun leaf(): Result<Int, Refusal.Missing> = TODO()
                fun singleton(): Result<Int, Refusal.Late> = TODO()
                fun infallible(): Result<Int, Nothing> = TODO()
                fun <E> generic(result: Result<Int, E>): Result<Int, E> = result
                """,
            ).shouldBeEmpty()
        }

        test("a parameter, a property and a nested type argument are read as well as a return type") {
            messagesIn(
                """
                val held: Result<Int, String>? = null
                fun take(result: Result<Int, String>) = Unit
                fun many(): List<Result<Int, String>> = emptyList()
                """,
            ) shouldHaveSize 3
        }

        test("an error hidden behind a type alias is resolved") {
            messagesIn("typealias Reason = String\n\nfun probe(): Result<Int, Reason> = TODO()") shouldHaveSize 1
        }

        test("an inferred return type is read off the function") {
            messagesIn("fun probe() = Result.Err(\"late\") as Result<Int, String>") shouldHaveSize 2
            messagesIn("private val one: Int = 1\n\nfun probe() = one").shouldBeEmpty()
        }

        test("kotlin.Result is reported as a return type, declared or inferred, and names ours") {
            messagesIn("fun probe(): kotlin.Result<Int> = TODO()").single() shouldContain
                "return com.cwfgw.result.Result<T, E>"
            messagesIn("fun probe() = runCatching { 1 }") shouldHaveSize 1
        }
    })
