package com.cwfgw.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain

private fun messagesIn(code: String): List<String> =
    RouteDispatcherShape(Config.empty).lint(code.trimIndent()).map { finding -> finding.message }

private fun routing(body: String): List<String> =
    messagesIn("fun Application.module() {\n    routing {\n$body\n    }\n}")

/** One handler the dispatcher may delegate to, and two that look like it and may not be. */
private const val HANDLERS =
    """
    private suspend fun RoutingContext.list(service: Service) = Unit
    internal suspend fun RoutingContext.shared(service: Service) = Unit
    private fun helper(service: Service) = Unit
    """

class RouteDispatcherShapeSpec :
    FunSpec({
        test("routing holding only xxxRoutes mounts passes, under a prefix, a condition or a nullable mount too") {
            routing(
                """
                healthRoutes()
                route("/api") {
                    employeeRoutes(service)
                    if (enabled) { devRoutes(service) }
                    if (enabled) devRoutes(service)
                }
                support.devRoutes?.invoke(this)
                """,
            ).shouldBeEmpty()
        }

        test("a verb, an unrelated call or an if with an else inside routing is reported") {
            routing("get(\"/x\") { call.respond(1) }").single() shouldContain
                "routing { } holds only xxxRoutes(...) calls"
            routing("route(\"/api\") { get(\"/x\") { list() } }") shouldHaveSize 1
            routing("println(1)") shouldHaveSize 1
            routing("if (enabled) devRoutes() else otherRoutes()") shouldHaveSize 1
        }

        test("a verb delegating to a private RoutingContext function passes") {
            messagesIn(
                """
                fun Route.employeeRoutes(service: Service) {
                    get("/employees") { list(service) }
                    route("/nested") {
                        post { list(service) }
                    }
                }
                $HANDLERS
                """,
            ).shouldBeEmpty()
        }

        test("a verb with its body inline is reported with the reasons, even at one line") {
            messagesIn("fun Route.employeeRoutes() {\n    get(\"/employees\") { call.respond(1) }\n}")
                .single() shouldContain "a failing test names the handler"
        }

        listOf(
            "two statements" to "list(service)\nlist(service)",
            "an empty body" to "",
            "a handler that is not private" to "shared(service)",
            "a helper that is not on RoutingContext" to "helper(service)",
            "a function from another file" to "elsewhere(service)",
        ).forEach { (shape, body) ->
            test("a verb whose body is $shape is reported") {
                messagesIn(
                    "fun Route.employeeRoutes(service: Service) {\n" +
                        "    get(\"/employees\") {\n$body\n    }\n}\n$HANDLERS",
                ) shouldHaveSize 1
            }
        }

        test("a verb outside a Route.xxxRoutes function, and a get that takes no lambda, are not read") {
            messagesIn("fun Route.other() {\n    get(\"/x\") { call.respond(1) }\n}").shouldBeEmpty()
            messagesIn("fun employeeRoutes() {\n    get(\"/x\") { call.respond(1) }\n}").shouldBeEmpty()
            messagesIn("fun Route.employeeRoutes(cache: Map<Int, Int>) {\n    cache.get(1)\n}").shouldBeEmpty()
        }
    })
