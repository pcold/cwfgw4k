package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private val DECLARATIONS =
    """
    fun target(name: String, active: Boolean, retired: Boolean = false) = Unit
    class Flagged(val on: Boolean)
    """.trimIndent()

private fun messagesIn(call: String): List<String> =
    PositionalBoolean(Config.empty)
        .lintWithContext(messageEnvironment, "$DECLARATIONS\nfun probe(flag: Boolean) {\n    $call\n}")
        .map { finding -> finding.message }

class PositionalBooleanSpec :
    FunSpec({
        test("a positional Boolean is reported by the name it should carry") {
            messagesIn("target(\"a\", true)").single() shouldContain "pass it as `active = …`"
            messagesIn("Flagged(flag)").single() shouldContain "pass it as `on = …`"
            messagesIn("target(\"a\", 1 > 0)") shouldHaveSize 1
        }

        test("every positional Boolean in a call is reported") {
            messagesIn("target(\"a\", true, false)") shouldHaveSize 2
            messagesIn("target(\"a\", true, retired = false)") shouldHaveSize 1
        }

        test("a named Boolean passes") {
            messagesIn("target(\"a\", active = true)").shouldBeEmpty()
            messagesIn("Flagged(on = flag)").shouldBeEmpty()
        }

        test("a Boolean passed where the parameter is generic is not a flag") {
            messagesIn("listOf(true, false)").shouldBeEmpty()
        }

        test("require and check pass, as their Boolean is the claim") {
            messagesIn("require(flag) { \"off\" }").shouldBeEmpty()
            messagesIn("check(flag)").shouldBeEmpty()
        }

        test("a Java callee and a function value have no name to pass it by") {
            messagesIn("java.util.concurrent.atomic.AtomicBoolean(true)").shouldBeEmpty()
            messagesIn("val sink: (Boolean) -> Unit = { }\n    sink(true)").shouldBeEmpty()
        }
    })
