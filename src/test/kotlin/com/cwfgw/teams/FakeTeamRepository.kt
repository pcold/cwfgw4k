package com.cwfgw.teams

import com.cwfgw.db.TransactionContext
import com.cwfgw.db.WriteTransactionContext
import com.cwfgw.jooq.keys.TEAM_ROSTERS_TEAM_ID_DRAFT_ROUND_KEY
import com.cwfgw.seasons.SeasonId
import com.cwfgw.testing.POSTGRES_UUID_ORDER
import com.cwfgw.testing.fakeTableOf
import com.cwfgw.testing.uniqueViolation
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.util.UUID

/** `ownership_pct` is numeric(5,2): Postgres answers two places whatever the request carried. */
private const val OWNERSHIP_SCALE = 2

private val teamOrdering: Comparator<Team> =
    compareBy<Team, Int?>(nullsLast()) { it.teamNumber }
        .thenBy { it.teamName }

private val rosterOrdering: Comparator<RosterEntry> =
    compareBy<RosterEntry, Int?>(nullsLast()) { it.draftRound }
        .thenBy { it.acquiredAt }

class FakeTeamRepository(
    initialTeams: List<Team> = emptyList(),
    initialRoster: List<RosterEntry> = emptyList(),
    initialRosterView: Map<SeasonId, List<RosterViewTeam>> = emptyMap(),
    private val teamIdFactory: () -> TeamId = { TeamId(UUID.randomUUID()) },
    private val rosterIdFactory: () -> RosterEntryId = { RosterEntryId(UUID.randomUUID()) },
    private val clock: () -> Instant = Instant::now,
) : TeamRepository {
    private val teams = fakeTableOf<TeamId, Team>()
    private val rosters = fakeTableOf<RosterEntryId, RosterEntry>()
    private val rosterViews = fakeTableOf<SeasonId, List<RosterViewTeam>>()

    init {
        initialTeams.forEach { team -> teams[team.id] = team }
        initialRoster.forEach { entry -> rosters[entry.id] = entry }
        rosterViews.putAll(initialRosterView)
    }

    context(ctx: TransactionContext)
    override fun findBySeason(seasonId: SeasonId): List<Team> =
        teams.values
            .filter { it.seasonId == seasonId }
            .sortedWith(teamOrdering)

    context(ctx: TransactionContext)
    override fun findBySeasons(seasonIds: Collection<SeasonId>): Map<SeasonId, List<Team>> =
        seasonIds.associateWith { findBySeason(it) }.filterValues { it.isNotEmpty() }

    context(ctx: WriteTransactionContext)
    override fun create(
        seasonId: SeasonId,
        request: NewTeam,
    ): Team {
        if (teams.values.any { it.seasonId == seasonId && it.teamName == request.teamName }) {
            throw uniqueViolation(UNIQUE_TEAM_NAME_PER_SEASON)
        }
        val now = clock()
        val team =
            Team(
                id = teamIdFactory(),
                seasonId = seasonId,
                ownerName = request.ownerName,
                teamName = request.teamName,
                teamNumber = request.teamNumber,
                createdAt = now,
                updatedAt = now,
            )
        teams[team.id] = team
        return team
    }

    context(ctx: TransactionContext)
    override fun findRostersBySeason(seasonId: SeasonId): List<RosterEntry> {
        val teamIdsInSeason = teams.values.filter { it.seasonId == seasonId }.map { it.id }.toSet()
        return rosters.values
            .filter { it.teamId in teamIdsInSeason }
            .sortedWith(
                compareBy(POSTGRES_UUID_ORDER) { entry: RosterEntry -> entry.teamId.value }.then(rosterOrdering),
            )
    }

    context(ctx: TransactionContext)
    override fun findRostersBySeasons(seasonIds: Collection<SeasonId>): Map<SeasonId, List<RosterEntry>> =
        seasonIds.associateWith { findRostersBySeason(it) }.filterValues { it.isNotEmpty() }

    context(ctx: WriteTransactionContext)
    override fun addToRoster(
        teamId: TeamId,
        request: NewRosterEntry,
    ): RosterEntry {
        val round = request.draftRound
        if (round != null && rosters.values.any { it.teamId == teamId && it.draftRound == round }) {
            throw uniqueViolation(TEAM_ROSTERS_TEAM_ID_DRAFT_ROUND_KEY.name)
        }
        val entry =
            RosterEntry(
                id = rosterIdFactory(),
                teamId = teamId,
                golferId = request.golferId,
                acquiredVia = request.acquiredVia ?: "free_agent",
                draftRound = request.draftRound,
                ownershipPct =
                    (request.ownershipPct ?: BigDecimal(100)).setScale(OWNERSHIP_SCALE, RoundingMode.HALF_UP),
                acquiredAt = clock(),
            )
        rosters[entry.id] = entry
        return entry
    }

    context(ctx: TransactionContext)
    override fun getRosterView(seasonId: SeasonId): List<RosterViewTeam> =
        rosterViews[seasonId].orEmpty()
}
