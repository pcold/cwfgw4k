package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain

private fun messagesIn(expression: String): List<String> =
    ChainDepth(Config.empty).lint("fun probe() {\n    $expression\n}").map { finding -> finding.message }

class ChainDepthSpec :
    FunSpec({
        test("three safe calls pass and a fourth is reported once") {
            messagesIn("a?.b?.c?.d").shouldBeEmpty()
            messagesIn("a?.b?.c?.d?.e").single() shouldContain "4 `?.` operators in one expression; extract a named val"
        }

        test("a plain dot between safe calls neither counts nor ends the chain") {
            messagesIn("a?.b?.c.x.d?.e").shouldBeEmpty()
            messagesIn("a?.b?.c.x.d?.e?.f").single() shouldContain "4 `?.` operators"
        }

        test("a chain inside an argument or a lambda is counted on its own") {
            messagesIn("a?.b?.c(d?.e?.f)").shouldBeEmpty()
            messagesIn("a?.b?.let { it.c?.d?.e }").shouldBeEmpty()
            messagesIn("f(a?.b?.c?.d?.e)").single() shouldContain "4 `?.` operators"
        }

        test("three scope functions in a row pass and a fourth is reported") {
            messagesIn("a.let { it }.also { }.run { this }").shouldBeEmpty()
            messagesIn("a.let { it }.also { }.run { this }.apply { }").single() shouldContain
                "4 scope functions in a row"
        }

        test("a leading with(subject) counts as the first scope function") {
            messagesIn("with(a) { this }.let { it }.also { }.apply { }").single() shouldContain
                "4 scope functions in a row"
        }

        test("any other call between scope functions restarts the count") {
            messagesIn("a.let { it }.also { }.trim().run { this }.apply { }").shouldBeEmpty()
        }

        test("a member called with, and a run() taking no lambda, are not scope functions") {
            messagesIn("registry.with(a).with(b).with(c).with(d)").shouldBeEmpty()
            messagesIn("a.run().run().run().run()").shouldBeEmpty()
        }
    })
