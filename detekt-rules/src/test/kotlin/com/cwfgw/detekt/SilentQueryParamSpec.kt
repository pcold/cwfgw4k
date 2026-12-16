package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain

private fun messagesIn(expression: String): List<String> =
    SilentQueryParam(Config.empty).lint("fun probe() = $expression").map { finding -> finding.message }

class SilentQueryParamSpec :
    FunSpec({
        test("a parse chained on a query parameter is reported, however the parameters are reached") {
            listOf(
                "call.request.queryParameters[\"limit\"]?.toIntOrNull()",
                "call.queryParameters[\"limit\"]?.toIntOrNull()",
                "queryParameters[\"id\"]?.let { it.toCompanyId() }",
            ).forEach { expression ->
                messagesIn(expression).single() shouldContain "use com.cwfgw.http.optionalQueryParam"
            }
        }

        test("a bare read, a property read, another parameter map and the helper itself pass") {
            messagesIn("call.request.queryParameters[\"q\"]").shouldBeEmpty()
            messagesIn("call.request.queryParameters[\"q\"] ?: \"\"").shouldBeEmpty()
            messagesIn("call.request.queryParameters[\"q\"]?.length").shouldBeEmpty()
            messagesIn("call.parameters[\"id\"]?.toCompanyId()").shouldBeEmpty()
            messagesIn("call.optionalQueryParam(\"limit\", String::toIntOrNull)").shouldBeEmpty()
        }
    })
