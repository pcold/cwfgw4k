package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private fun messagesIn(code: String): List<String> =
    TypeEncodedName(Config.empty)
        .lintWithContext(messageEnvironment, code.trimIndent())
        .map { finding -> finding.message }

class TypeEncodedNameSpec :
    FunSpec({
        context("a name ending or starting in its own type is reported") {
            withData(
                "val employeeList: List<Int> = emptyList()",
                "val employeeList: MutableList<Int>? = null",
                "val employeeList = listOf(1)",
                "val EMPLOYEE_LIST = listOf(1)",
                "val employeeSSNList = listOf(1)",
                "val _employeeList = listOf(1)",
                "val lstEmployee = listOf(1)",
                "val rateMap = mapOf(1 to 2)",
                "val idSet = setOf(1)",
                "val idArray = arrayOf(1)",
                "val idArray = intArrayOf(1)",
                "val nameStr = \"a\"",
                "val nameStr = System.getProperty(\"a\")",
                "val nameString = \"a\"",
                "val strName: String? = null",
                "val managerOpt: Int? = null",
                "val managerOpt = java.util.Optional.of(1)",
                "val m_name = 1",
            ) { code -> messagesIn(code).single() shouldContain "spells its type; name it for what it holds" }
        }

        test("every declaration that holds a value is read") {
            messagesIn(
                """
                class Probe(val memberList: List<Int>, plainList: List<Int>) {
                    val heldList = memberList
                    fun run(argumentList: List<Int>, callback: (typeList: List<Int>) -> Unit) {
                        val localList = argumentList
                        val (pairList, other) = localList to 1
                        listOf(localList).forEach { lambdaList -> callback(lambdaList) }
                        for (loopList in listOf(localList)) callback(loopList)
                    }
                }
                """,
            ) shouldHaveSize 9
        }

        test("a word the type does not bear out passes") {
            messagesIn(
                """
                class PriceList

                val priceList = PriceList()
                val charSet = Charsets.UTF_8
                val siteMap = "sitemap.xml"
                val optOut: Int? = null
                val lastOpt = 1
                """,
            ).shouldBeEmpty()
        }

        test("a word inside another, or standing alone, passes") {
            messagesIn(
                """
                val waitlist = listOf(1)
                val bitmap = mapOf(1 to 2)
                val list = listOf(1)
                val _list = listOf(1)
                val listing = listOf(1)
                val streetName = "a"
                val stringent = "a"
                """,
            ).shouldBeEmpty()
        }

        test("a function and a class are not read") {
            messagesIn("class IdList : ArrayList<Int>()\nfun idList() = listOf(1)").shouldBeEmpty()
        }

        test("a suppression silences it") {
            messagesIn("@Suppress(\"TypeEncodedName\")\nval idList = listOf(1)").shouldBeEmpty()
        }
    })
