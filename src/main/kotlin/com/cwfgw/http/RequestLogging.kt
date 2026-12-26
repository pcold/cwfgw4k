package com.cwfgw.http

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.calllogging.processingTimeMillis
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import org.slf4j.event.Level

private val UUID_SEGMENT =
    Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
private val NUMERIC_SEGMENT = Regex("(?<=/)\\d+(?=/|$)")
private val SCORECARD_KEY_SEGMENT = Regex("(?<=/scorecards/)[^/]+")

/**
 * Keeps the `route` label of the Cloud Logging metrics in `ops/` bounded, so a route with a new kind of id in its
 * path needs a rule here. A scorecard key needs its own, since a team partner's ESPN id (`team:401:0`) is neither a
 * UUID nor a number, and a Vite asset name changes with every deploy.
 */
fun normalizeRoute(path: String): String =
    when {
        path.startsWith("/assets/") -> "/assets/*"
        else ->
            path.replace(SCORECARD_KEY_SEGMENT, ":key")
                .replace(UUID_SEGMENT, ":id")
                .replace(NUMERIC_SEGMENT, ":n")
    }

/**
 * The line this emits is the Cloud Logging metric in `ops/`. Changing it without that
 * config breaks the api-usage dashboard.
 */
internal fun Application.installRequestLogging() {
    install(CallLogging) {
        level = Level.INFO
        format { call ->
            val method = call.request.httpMethod.value
            val route = normalizeRoute(call.request.path())
            val status = call.response.status()?.value ?: 0
            val durationMs = call.processingTimeMillis()
            "cwfgw4k.request method=$method route=$route status=$status duration_ms=$durationMs"
        }
    }
}
