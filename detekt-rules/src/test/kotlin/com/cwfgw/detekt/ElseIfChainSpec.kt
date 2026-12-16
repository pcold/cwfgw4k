package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private fun messagesIn(body: String): List<String> =
    ElseIfChain(Config.empty).lint("fun probe(x: Int) {\n$body\n}").map { finding -> finding.message }

class ElseIfChainSpec :
    FunSpec({
        test("two branches pass, with or without an else") {
            messagesIn("if (x == 1) a() else b()").shouldBeEmpty()
            messagesIn("if (x == 1) a() else if (x == 2) b()").shouldBeEmpty()
        }

        test("a third branch is reported once for the whole chain, however it ends") {
            messagesIn("if (x == 1) a() else if (x == 2) b() else c()").single() shouldContain
                "chain of 3 branches; use `when`"
            messagesIn("if (x == 1) a() else if (x == 2) b() else if (x == 3) c()").single() shouldContain "3 branches"
            messagesIn("if (x == 1) a() else if (x == 2) b() else if (x == 3) c() else d()").single() shouldContain
                "4 branches"
        }

        test("an if nested in a block is its own chain") {
            messagesIn("if (x == 1) a() else {\n    if (x == 2) b() else c()\n}").shouldBeEmpty()
            messagesIn("if (x == 1) {\n    if (x == 2) a() else if (x == 3) b() else c()\n} else d()") shouldHaveSize 1
        }

        test("a when passes") {
            messagesIn("when (x) {\n    1 -> a()\n    2 -> b()\n    else -> c()\n}").shouldBeEmpty()
        }
    })
