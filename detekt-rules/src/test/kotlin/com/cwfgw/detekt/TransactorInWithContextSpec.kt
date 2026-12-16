package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private val TRANSACTOR_STUB =
    """
    package com.cwfgw.db

    class Transactor {
        suspend fun <T> inTransaction(block: suspend () -> T): T = block()
    }
    """.trimIndent()

private val COROUTINES_STUB =
    """
    package kotlinx.coroutines

    suspend fun <T> withContext(context: Any, block: suspend () -> T): T = block()
    suspend fun <T> coroutineScope(block: suspend () -> T): T = block()
    """.trimIndent()

private fun messagesIn(body: String): List<String> =
    TransactorInWithContext(Config.empty)
        .lintWithContext(
            messageEnvironment,
            """
            import com.cwfgw.db.Transactor
            import kotlinx.coroutines.coroutineScope
            import kotlinx.coroutines.withContext

            class Other { suspend fun <T> inTransaction(block: suspend () -> T): T = block() }

            suspend fun probe(db: Transactor, other: Other) {
                $body
            }
            """.trimIndent(),
            TRANSACTOR_STUB,
            COROUTINES_STUB,
        ).map { finding -> finding.message }

class TransactorInWithContextSpec :
    FunSpec({
        test("a Transactor call inside withContext is reported, directly or under another lambda") {
            messagesIn("withContext(1) { db.inTransaction { } }").single() shouldContain "drop the withContext"
            messagesIn("withContext(1) { coroutineScope { db.inTransaction { } } }") shouldHaveSize 1
        }

        test("a Transactor call outside withContext, or containing one, passes") {
            messagesIn("db.inTransaction { }").shouldBeEmpty()
            messagesIn("coroutineScope { db.inTransaction { } }").shouldBeEmpty()
            messagesIn("db.inTransaction { withContext(1) { } }").shouldBeEmpty()
        }

        test("another type's inTransaction passes") {
            messagesIn("withContext(1) { other.inTransaction { } }").shouldBeEmpty()
        }
    })
