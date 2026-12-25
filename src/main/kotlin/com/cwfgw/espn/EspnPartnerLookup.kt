package com.cwfgw.espn

import com.cwfgw.golfers.surnameKey
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val log = KotlinLogging.logger {}

/** Names a team's athletes, where the scoreboard sends "Last/Last" alone. ESPN answers 404 with `/pga` in the path. */
const val ESPN_DEFAULT_LEADERBOARD_URL: String =
    "https://site.web.api.espn.com/apis/site/v2/sports/golf/leaderboard"

/** Holds up a page load, so it is short. ESPN answers in about a second. */
internal val PARTNER_LOOKUP_TIMEOUT: Duration = 3.seconds

/** Picks up a partner replaced before play, since ESPN can keep the old team name; long enough to span a round. */
internal val PARTNER_CACHE_TTL: Duration = 1.days

/** Longer than the scoreboard's own cache, or a leaderboard that is down would slow every scoreboard load. */
internal val PARTNER_RETRY_DELAY: Duration = 5.minutes

private const val MAX_CACHED_EVENTS: Long = 100

internal class EspnPartnerLookup(
    private val httpClient: HttpClient,
    private val leaderboardUrl: String,
    private val timeout: Duration = PARTNER_LOOKUP_TIMEOUT,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val partnersByEvent: Cache<String, KnownPartners> =
        Caffeine.newBuilder().maximumSize(MAX_CACHED_EVENTS).build()

    /** By event: two dates of one event can load at once, and a late failure would undo what the other found. */
    private val loading = ConcurrentHashMap<String, Mutex>()

    /** Never throws for a leaderboard failure: a team never yet identified keeps its surname rows. */
    suspend fun identifyPartners(event: EspnTournament): EspnTournament {
        val teams = event.partnerTeams()
        if (teams.isEmpty()) return event
        val known =
            currentPartners(event.espnId, teams)
                ?: loading.computeIfAbsent(event.espnId) { Mutex() }
                    .withLock { currentPartners(event.espnId, teams) ?: load(event.espnId, teams) }
        val athleteBySlot =
            teams.flatMap { team -> team.slotIds.zip(known.athletesByTeam[team].orEmpty()) }.toMap()
        return event.copy(competitors = event.competitors.map { row -> row.identifiedAs(athleteBySlot[row.espnId]) })
    }

    private fun currentPartners(
        eventId: String,
        teams: Set<PartnerTeam>,
    ): KnownPartners? = partnersByEvent.getIfPresent(eventId)?.takeIf { it.isCurrentFor(teams) }

    /** A team this answer lacks keeps its previous partners, which are likelier right than a surname. */
    private suspend fun load(
        eventId: String,
        teams: Set<PartnerTeam>,
    ): KnownPartners {
        val started = timeSource.markNow()
        val rosters = withTimeoutOrNull(timeout) { fetchRosters(eventId) }.orEmpty()
        val answered = teams.identifiedFrom(rosters)
        val athletesByTeam = partnersByEvent.getIfPresent(eventId)?.athletesByTeam.orEmpty() + answered
        val missing = teams.size - answered.size
        val elapsed = started.elapsedNow().inWholeMilliseconds
        log.info { "cwfgw4k.espn event=partner-lookup teams=${teams.size} missing=$missing duration_ms=$elapsed" }
        val lifetime = if (missing == 0) PARTNER_CACHE_TTL else PARTNER_RETRY_DELAY
        return KnownPartners(athletesByTeam, loadedFor = teams, refreshAt = timeSource.markNow() + lifetime)
            .also { partnersByEvent.put(eventId, it) }
    }

    // Every failure: ktor has a type of its own for a cut-off body, a bad header and a redirect loop.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun fetchRosters(eventId: String): Map<String, List<EspnAthlete>> =
        try {
            val body = httpClient.get(leaderboardUrl) { parameter("event", eventId) }.bodyIfOk(subject = eventId)
            parseRosters(body, eventId)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log.warn(e) { "ESPN leaderboard lookup of team partners failed" }
            emptyMap()
        }
}

/** [loadedFor] so a team ESPN adds or renames is looked up at once, not when the entry expires. */
private data class KnownPartners(
    val athletesByTeam: Map<PartnerTeam, List<EspnAthlete>>,
    val loadedFor: Set<PartnerTeam>,
    val refreshAt: TimeMark,
) {
    fun isCurrentFor(teams: Set<PartnerTeam>): Boolean = loadedFor == teams && refreshAt.hasNotPassedNow()
}

/** [slotIds] and [surnames] are in the scoreboard's order, which numbers the slots a manual link is stored under. */
private data class PartnerTeam(
    val teamId: String,
    val slotIds: List<String>,
    val surnames: List<String>,
)

private fun EspnTournament.partnerTeams(): Set<PartnerTeam> =
    competitors
        .filter { it.hasSyntheticId }
        .groupBy { it.pairKey.orEmpty() }
        .map { (pairKey, rows) ->
            PartnerTeam(
                teamId = pairKey.removePrefix(TEAM_PAIR_KEY_PREFIX),
                slotIds = rows.map { it.espnId },
                surnames = rows.map { it.name },
            )
        }.toSet()

/** Not checked against the surnames: ESPN reuses team ids and can leave an earlier pairing's name on them. */
private fun Set<PartnerTeam>.identifiedFrom(
    rosters: Map<String, List<EspnAthlete>>,
): Map<PartnerTeam, List<EspnAthlete>> =
    associateWith { team -> rosters[team.teamId].orEmpty() }
        .filter { (team, athletes) -> athletes.isCompleteFor(team) }
        .mapValues { (team, athletes) -> athletes.inSlotOrder(team.surnames) }

private fun List<EspnAthlete>.isCompleteFor(team: PartnerTeam): Boolean =
    size == team.surnames.size &&
        all { it.espnId.isNotBlank() && it.name.isNotBlank() } &&
        distinctBy { it.espnId }.size == size

private fun EspnCompetitor.identifiedAs(athlete: EspnAthlete?): EspnCompetitor =
    if (athlete == null) this else copy(espnId = athlete.espnId, name = athlete.name, partnerSlotId = espnId)

/**
 * ESPN orders a roster and a team's name independently, so a roster is turned round when that fits the surnames
 * better. On a tie, such as two brothers, the roster's own order stands.
 */
private fun List<EspnAthlete>.inSlotOrder(surnames: List<String>): List<EspnAthlete> =
    listOf(this, reversed()).maxBy { order ->
        order.zip(surnames).count { (athlete, surname) -> surnameKey(athlete.name) == surnameKey(surname) }
    }

/** Reads a null athlete or name in a roster as its default, so it costs only its own team. */
private val leaderboardJson: Json = Json(espnJson) { coerceInputValues = true }

/** By team id. */
private fun parseRosters(
    body: String,
    eventId: String,
): Map<String, List<EspnAthlete>> =
    leaderboardJson.decodeFromString<LeaderboardJson>(body).events
        .filter { it.id == eventId }
        .flatMap { event -> event.competitions.flatMap(LeaderboardCompetitionJson::competitors) }
        .associate { team ->
            team.id to team.roster.map { EspnAthlete(espnId = it.athlete.id, name = it.athlete.displayName) }
        }

@Serializable
internal data class LeaderboardJson(val events: List<LeaderboardEventJson>)

@Serializable
internal data class LeaderboardEventJson(
    val id: String,
    val competitions: List<LeaderboardCompetitionJson> = emptyList(),
)

@Serializable
internal data class LeaderboardCompetitionJson(val competitors: List<LeaderboardTeamJson> = emptyList())

@Serializable
internal data class LeaderboardTeamJson(
    val id: String,
    val roster: List<LeaderboardRosterEntryJson> = emptyList(),
)

@Serializable
internal data class LeaderboardRosterEntryJson(val athlete: LeaderboardAthleteJson = LeaderboardAthleteJson())

@Serializable
internal data class LeaderboardAthleteJson(
    val id: String = "",
    val displayName: String = "",
)
