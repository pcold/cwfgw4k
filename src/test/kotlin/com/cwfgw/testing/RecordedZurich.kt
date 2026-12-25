package com.cwfgw.testing

import com.cwfgw.espn.ESPN_DEFAULT_LEADERBOARD_URL
import com.cwfgw.espn.EspnAthlete
import com.cwfgw.espn.EspnClient
import com.cwfgw.espn.EspnTournament
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Url
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue

internal const val ZURICH_ESPN_ID: String = "401811943"
internal val ZURICH_DATE: LocalDate = LocalDate.parse("2026-04-23")
internal const val ZURICH_TEAM_COUNT: Int = 74

/** Answers the leaderboard request in the recording's place, or null to let the recording answer. */
internal typealias LeaderboardFault = suspend MockRequestHandleScope.() -> HttpResponseData?

/**
 * The 2026 Zurich Classic as ESPN answered it, whole field included and cut to the fields the client reads. [fault]
 * can be swapped mid-test, which is how a spec has the leaderboard fail and then recover.
 */
internal class RecordedZurich(
    @Volatile var fault: LeaderboardFault = { null },
) {
    private val teams: List<JsonObject> =
        recordedJson.getValue("leaderboard").jsonObject.onlyIn("events").onlyIn("competitions")
            .getValue("competitors").jsonArray.map(JsonElement::jsonObject)

    /** Every leaderboard request, in the order they arrived. */
    val leaderboardRequests: ConcurrentLinkedQueue<Url> = ConcurrentLinkedQueue()

    val client: EspnClient =
        espnClientOver { request ->
            if (request.url.toString().substringBefore('?') != ESPN_DEFAULT_LEADERBOARD_URL) {
                respond(recordedJson.getValue("scoreboard").toString())
            } else {
                leaderboardRequests += request.url
                fault() ?: respond(leaderboardWith())
            }
        }

    /** Each team's athletes by its pair key, read from the recording and not through the client under test. */
    val athletesByPairKey: Map<String, Set<EspnAthlete>> =
        teams.associate { team ->
            "team:${team.text("id")}" to
                team.getValue("roster").jsonArray.map { entry ->
                    val athlete = entry.jsonObject.getValue("athlete").jsonObject
                    EspnAthlete(espnId = athlete.text("id"), name = athlete.text("displayName"))
                }.toSet()
        }

    /** The recorded leaderboard under [eventId], with the raw JSON in [rosters] in place of those teams' own. */
    fun leaderboardWith(
        rosters: Map<String, String> = emptyMap(),
        eventId: String = ZURICH_ESPN_ID,
    ): String {
        val competitors =
            teams.map { team ->
                val roster = rosters[team.text("id")] ?: return@map team
                JsonObject(team + ("roster" to Json.parseToJsonElement(roster)))
            }
        val competition = JsonObject(mapOf("competitors" to JsonArray(competitors)))
        val event =
            buildJsonObject {
                put("id", eventId)
                put("competitions", JsonArray(listOf(competition)))
            }
        return JsonObject(mapOf("events" to JsonArray(listOf(event)))).toString()
    }

    /** A different [date] misses the scoreboard cache, so it is a second load of the same event. */
    suspend fun fetch(date: LocalDate = ZURICH_DATE): EspnTournament = client.fetchScoreboard(date).single()
}

/** One roster as the leaderboard sends it. */
internal fun rosterOf(vararg athletes: EspnAthlete): String =
    athletes.joinToString(prefix = "[", postfix = "]") { athlete ->
        """{"athlete": {"id": "${athlete.espnId}", "displayName": "${athlete.name}"}}"""
    }

private fun JsonObject.onlyIn(field: String): JsonObject = getValue(field).jsonArray.single().jsonObject

private fun JsonObject.text(field: String): String = getValue(field).jsonPrimitive.content

private val recordedJson: JsonObject by lazy {
    val resource = checkNotNull(RecordedZurich::class.java.getResource("/espn/zurich-2026.json"))
    Json.parseToJsonElement(resource.readText()).jsonObject
}
