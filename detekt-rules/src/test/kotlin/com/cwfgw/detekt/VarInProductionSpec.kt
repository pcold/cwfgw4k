package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private fun findingsIn(code: String): List<Finding> = VarInProduction(Config.empty).lint(code.trimIndent())

class VarInProductionSpec :
    FunSpec({
        test("a var is reported wherever it can be declared") {
            findingsIn(
                """
                var topLevel = 1

                class Probe(var constructed: Int) {
                    var member = 2

                    fun run() {
                        var local = 3
                        var (left, right) = 1 to 2
                    }
                }
                """,
            ).onEach { finding -> finding.message shouldContain "use a `val`" } shouldHaveSize 5
        }

        test("a val is not reported") {
            findingsIn(
                """
                class Probe(val constructed: Int, plain: Int) {
                    val member = 2

                    fun run() {
                        val (left, right) = 1 to 2
                    }
                }
                """,
            ).shouldBeEmpty()
        }

        test("a reasoned waiver on the var, or on its class, silences it") {
            findingsIn(
                """
                @Suppress("VarInProduction") // Both fields are reassigned together, and a val cannot say that.
                class Holder {
                    private var cancelled = false
                    private var reason = ""
                }

                fun probe() {
                    @Suppress("VarInProduction") // A page cursor.
                    var cursor = 0
                }
                """,
            ).shouldBeEmpty()
        }

        test("a waiver without a reason is itself the finding") {
            findingsIn(
                """
                @Suppress("VarInProduction")
                var cursor = 0
                """,
            ).single().message shouldContain "a @Suppress of VarInProduction needs its reason"
        }
    })
