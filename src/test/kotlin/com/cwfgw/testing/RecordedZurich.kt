package com.cwfgw.testing

import com.cwfgw.espn.ESPN_DEFAULT_CORE_BASE_URL
import com.cwfgw.espn.EspnAthlete
import com.cwfgw.espn.EspnClient
import com.cwfgw.espn.EspnTournament
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue

internal const val ZURICH_ESPN_ID: String = "401811943"
internal val ZURICH_DATE: LocalDate = LocalDate.parse("2026-04-23")
internal const val ZURICH_TEAM_COUNT: Int = 74

/** One list, a roster per team and a record per partner. */
internal const val ZURICH_CORE_REQUESTS: Int = 1 + ZURICH_TEAM_COUNT + 2 * ZURICH_TEAM_COUNT

private const val COMPETITORS_PATH: String = "/leagues/pga/events/$ZURICH_ESPN_ID/competitions/11724/competitors"

internal fun rosterPath(teamId: String): String = "$COMPETITORS_PATH/$teamId/roster"

/** Answers a core API request in the recording's place, or null to let the recording answer. */
internal typealias CoreFault = suspend MockRequestHandleScope.(path: String) -> HttpResponseData?

/**
 * The 2026 Zurich Classic as ESPN answered it, whole field included and cut to the fields the client reads. [fault]
 * can be swapped mid-test, which is how a spec has the core API fail and then recover.
 */
internal class RecordedZurich(
    @Volatile var fault: CoreFault = { null },
) {
    private val recording = recordedJson
    private val core = recording.getValue("core").jsonObject

    /** The path of every core API request, in the order they arrived. */
    val coreRequests: ConcurrentLinkedQueue<String> = ConcurrentLinkedQueue()

    val client: EspnClient =
        espnClientOver { request ->
            val url = request.url.toString().substringBefore('?')
            if (!url.startsWith(ESPN_DEFAULT_CORE_BASE_URL)) {
                respond(recording.getValue("scoreboard").toString())
            } else {
                val path = url.removePrefix(ESPN_DEFAULT_CORE_BASE_URL)
                coreRequests += path
                fault(path)
                    ?: core[path]?.let { respond(it.toString()) }
                    ?: respondError(HttpStatusCode.NotFound)
            }
        }

    /** Each team's athletes by its pair key, read from the recording and not through the client under test. */
    val athletesByPairKey: Map<String, Set<EspnAthlete>> =
        core.getValue(COMPETITORS_PATH).jsonObject.getValue("items").jsonArray.associate { item ->
            val teamId = item.jsonObject.getValue("id").jsonPrimitive.content
            "team:$teamId" to
                core.getValue(rosterPath(teamId)).jsonObject.getValue("entries").jsonArray.map { entry ->
                    val athleteId = entry.jsonObject.getValue("playerId").jsonPrimitive.content
                    val athlete = core.getValue("/athletes/$athleteId").jsonObject
                    EspnAthlete(espnId = athleteId, name = athlete.getValue("fullName").jsonPrimitive.content)
                }.toSet()
        }

    /** A different [date] misses the scoreboard cache, so it is a second load of the same event. */
    suspend fun fetch(date: LocalDate = ZURICH_DATE): EspnTournament = client.fetchScoreboard(date).single()
}

private val recordedJson: JsonObject by lazy {
    val resource = checkNotNull(RecordedZurich::class.java.getResource("/espn/zurich-2026.json"))
    Json.parseToJsonElement(resource.readText()).jsonObject
}
