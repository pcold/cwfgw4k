package com.cwfgw.espn

import com.cwfgw.golfers.surnameKey
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

private val log = KotlinLogging.logger {}

/** The only ESPN API that says which athletes make up a team: the scoreboard sends "Last/Last" alone. */
const val ESPN_DEFAULT_CORE_BASE_URL: String = "https://sports.core.api.espn.com/v2/sports/golf"

/** Well inside Cloud Run's 90-second request limit, so a hanging core API delays a finalize instead of failing it. */
private val DEFAULT_LOOKUP_BUDGET: Duration = 20.seconds

/** Picks up a partner replaced before play, since ESPN can keep the old team name; long enough to span a round. */
internal val PARTNER_CACHE_TTL: Duration = 1.days

private const val MAX_CONCURRENT_TEAMS: Int = 16
private const val MAX_CACHED_TEAMS: Long = 1_000

/** Above any field ESPN lists (80 teams in 2025), so the list always fits one page. */
private const val COMPETITOR_PAGE_SIZE: Int = 500

/**
 * Teams are cached one by one and only when complete, so a failed team is retried by the next scoreboard load
 * without asking again for the others.
 */
internal class EspnPartnerLookup(
    private val httpClient: HttpClient,
    private val coreBaseUrl: String,
    private val budget: Duration = DEFAULT_LOOKUP_BUDGET,
    ticker: Ticker = Ticker.systemTicker(),
) {
    private val athletesByTeam: Cache<PartnerTeam, List<EspnAthlete>> =
        Caffeine.newBuilder()
            .maximumSize(MAX_CACHED_TEAMS)
            .expireAfterWrite(PARTNER_CACHE_TTL.toJavaDuration())
            .ticker(ticker)
            .build()

    /** Never throws for a core API failure: a team ESPN can't identify keeps its surname rows. */
    suspend fun identifyPartners(event: EspnTournament): EspnTournament {
        val teams = event.partnerTeams()
        if (teams.isEmpty()) return event
        val unknown = teams.filter { athletesByTeam.getIfPresent(it) == null }
        if (unknown.isNotEmpty()) loadWithinBudget(event, unknown)
        val athleteBySlot =
            teams.flatMap { team -> team.slotIds.zip(athletesByTeam.getIfPresent(team).orEmpty()) }.toMap()
        return event.copy(competitors = event.competitors.map { row -> row.identifiedAs(athleteBySlot[row.espnId]) })
    }

    private suspend fun loadWithinBudget(
        event: EspnTournament,
        teams: List<PartnerTeam>,
    ) {
        val started = System.currentTimeMillis()
        withTimeoutOrNull(budget) {
            loadTeams(event, teams)
            // Once more for a team lost to a passing failure: finalize writes what this load found.
            loadTeams(event, teams.filter { athletesByTeam.getIfPresent(it) == null })
        }
        val missing = teams.count { athletesByTeam.getIfPresent(it) == null }
        val elapsed = System.currentTimeMillis() - started
        log.info {
            "cwfgw4k.espn event=partner-lookup teams=${teams.size} missing=$missing duration_ms=$elapsed"
        }
    }

    /** The list goes first, so an unreachable core API costs one request and not one per team. */
    private suspend fun loadTeams(
        event: EspnTournament,
        teams: List<PartnerTeam>,
    ) {
        val competitionId = event.competitionId
        if (teams.isEmpty() || competitionId == null) return
        val competitorsUrl =
            "$coreBaseUrl/leagues/pga/events/${event.espnId}/competitions/$competitionId/competitors"
        val listed =
            orNullOnFailure {
                fetchCore<CoreCompetitorsJson>("$competitorsUrl?limit=$COMPETITOR_PAGE_SIZE")
                    .items.map { it.id }.toSet()
            } ?: return
        val permits = Semaphore(MAX_CONCURRENT_TEAMS)
        coroutineScope {
            teams.filter { it.teamId in listed }
                .map { team -> async { permits.withPermit { loadTeam(competitorsUrl, team) } } }
                .awaitAll()
        }
    }

    private suspend fun loadTeam(
        competitorsUrl: String,
        team: PartnerTeam,
    ) {
        val athletes = orNullOnFailure { fetchAthletes("$competitorsUrl/${team.teamId}/roster") } ?: return
        val identified = athletes.filter { it.espnId.isNotBlank() && it.name.isNotBlank() }.distinctBy { it.espnId }
        val isComplete = athletes.size == team.surnames.size && identified.size == athletes.size
        // Not checked against the surnames: ESPN reuses team ids and can leave an earlier pairing's name on them.
        if (isComplete) athletesByTeam.put(team, athletes.inSlotOrder(team.surnames))
    }

    private suspend fun fetchAthletes(rosterUrl: String): List<EspnAthlete> =
        coroutineScope {
            fetchCore<CoreRosterJson>(rosterUrl).entries
                .map { entry -> async { fetchCore<CoreAthleteJson>("$coreBaseUrl/athletes/${entry.playerId}") } }
                .awaitAll()
                .map { EspnAthlete(espnId = it.id, name = it.fullName) }
        }

    private suspend inline fun <reified T> fetchCore(url: String): T =
        espnJson.decodeFromString(httpClient.get(url).bodyIfOk(subject = url))

    // Every failure: ktor has a type of its own for a cut-off body, a bad header and a redirect loop.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> orNullOnFailure(fetch: suspend () -> T): T? =
        try {
            fetch()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log.warn(e) { "ESPN core API lookup of team partners failed" }
            null
        }
}

/** [slotIds] and [surnames] are in the scoreboard's order, which numbers the slots a manual link is stored under. */
private data class PartnerTeam(
    val eventId: String,
    val teamId: String,
    val slotIds: List<String>,
    val surnames: List<String>,
)

private fun EspnTournament.partnerTeams(): List<PartnerTeam> =
    competitors
        .filter { it.hasSyntheticId }
        .groupBy { it.pairKey.orEmpty() }
        .map { (pairKey, rows) ->
            PartnerTeam(
                eventId = espnId,
                teamId = pairKey.removePrefix(TEAM_PAIR_KEY_PREFIX),
                slotIds = rows.map { it.espnId },
                surnames = rows.map { it.name },
            )
        }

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

@Serializable
internal data class CoreCompetitorsJson(val items: List<CoreCompetitorJson>)

@Serializable
internal data class CoreCompetitorJson(val id: String)

@Serializable
internal data class CoreRosterJson(val entries: List<CoreRosterEntryJson>)

/** The id is used rather than the entry's athlete link, which ESPN sends as plain `http`. */
@Serializable
internal data class CoreRosterEntryJson(val playerId: Long)

@Serializable
internal data class CoreAthleteJson(
    val id: String,
    val fullName: String,
)
