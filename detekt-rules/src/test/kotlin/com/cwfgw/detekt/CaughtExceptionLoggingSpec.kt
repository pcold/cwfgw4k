package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private val PRELUDE =
    """
    import io.github.oshai.kotlinlogging.KotlinLogging
    import org.slf4j.LoggerFactory

    private val log = KotlinLogging.logger {}
    private val slf4j = LoggerFactory.getLogger("probe")

    private fun work() = Unit

    """.trimIndent()

private fun messagesIn(handler: String, parameter: String = "e"): List<String> =
    CaughtExceptionLogging(Config.empty)
        .lintWithContext(
            messageEnvironment,
            "$PRELUDE\nfun probe() {\n    try {\n        work()\n" +
                "    } catch ($parameter: IllegalStateException) {\n$handler\n    }\n}",
        ).map { finding -> finding.message }

class CaughtExceptionLoggingSpec :
    FunSpec({
        test("a catch that neither logs nor throws is swallowed, named or not") {
            messagesIn("work()").single() shouldContain "this catch swallows the exception"
            messagesIn("").single() shouldContain "this catch swallows the exception"
            messagesIn("work()", parameter = "_").single() shouldContain "this catch swallows the exception"
        }

        test("reading a field off the exception does not surface it") {
            messagesIn("println(e.message)").single() shouldContain "this catch swallows the exception"
        }

        test("a throw passes, rethrown, wrapped or on one branch") {
            messagesIn("throw e").shouldBeEmpty()
            messagesIn("throw IllegalArgumentException(\"wrapped\", e)").shouldBeEmpty()
            messagesIn("if (e.message == null) throw e").shouldBeEmpty()
        }

        test("a warn or error carrying the throwable passes on either logger") {
            messagesIn("log.warn(e) { \"failed\" }").shouldBeEmpty()
            messagesIn("log.error(e) { \"failed\" }").shouldBeEmpty()
            messagesIn("log.atWarn { cause = e }").shouldBeEmpty()
            messagesIn("slf4j.warn(\"failed\", e)").shouldBeEmpty()
        }

        test("a quieter level is reported") {
            messagesIn("log.debug(e) { \"failed\" }").single() shouldContain "logged at debug; log it at warn or error"
            messagesIn("slf4j.info(\"failed\", e)").single() shouldContain "logged at info"
        }

        test("a log that drops the throwable is reported, even when its message quotes it") {
            messagesIn("log.warn { \"failed\" }").single() shouldContain "drops the caught exception"
            messagesIn("log.error { \"failed: \${e.message}\" }").single() shouldContain "drops the caught exception"
        }

        test("a nested catch answers for itself") {
            messagesIn(
                "try {\n    work()\n} catch (inner: IllegalStateException) {\n    throw inner\n}",
            ).single() shouldContain "this catch swallows the exception"
        }

        test("a log outside a catch is not read") {
            CaughtExceptionLogging(Config.empty)
                .lintWithContext(messageEnvironment, "$PRELUDE\nfun probe() = log.debug { \"fine\" }")
                .shouldBeEmpty()
        }

        test("a suppression on the function silences it") {
            CaughtExceptionLogging(Config.empty)
                .lintWithContext(
                    messageEnvironment,
                    "@Suppress(\"CaughtExceptionLogging\")\n" +
                        "fun probe() {\n    try { println() } catch (_: IllegalStateException) { }\n}",
                ) shouldHaveSize 0
        }
    })
