package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private fun findingsIn(body: String): List<Finding> =
    NonLocalReturn(Config.empty).lint("fun probe(items: List<Int>): Int {\n$body\n    return 0\n}")

class NonLocalReturnSpec :
    FunSpec({
        test("a return buried in a lambda's body is reported") {
            findingsIn("items.forEach { if (it > 1) return it }").single().message shouldContain "use `return@label`"
            findingsIn("items.forEach { item ->\n    println(item)\n    return item\n}") shouldHaveSize 1
        }

        test("a lambda that is only the return passes") {
            findingsIn("val first = items.firstOrNull() ?: 1\nitems.getOrElse(0) { return 1 }").shouldBeEmpty()
            findingsIn("items.firstOrNull()?.let { found -> return found }").shouldBeEmpty()
        }

        test("a labeled return passes") {
            findingsIn("items.map { if (it > 1) return@map it else 0 }").shouldBeEmpty()
            findingsIn("items.map named@{ if (it > 1) return@named it else 0 }").shouldBeEmpty()
        }

        test("a return from a function nested in a lambda passes, as it leaves that function") {
            findingsIn("items.map {\n    fun inner(): Int {\n        return it\n    }\n    inner()\n}").shouldBeEmpty()
            findingsIn("items.map(fun(item: Int): Int {\n    return item\n})").shouldBeEmpty()
        }

        test("the outer of two lambdas does not excuse a return in the inner one") {
            findingsIn("items.forEach { outer -> items.forEach { if (it == outer) return it } }") shouldHaveSize 1
        }

        test("a suppression silences it") {
            findingsIn(
                "@Suppress(\"NonLocalReturn\")\nval found = items.map { if (it > 1) return it else 0 }",
            ).shouldBeEmpty()
        }
    })
