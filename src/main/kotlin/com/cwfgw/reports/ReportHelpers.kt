package com.cwfgw.reports

import com.cwfgw.scoring.PayoutTable
import com.cwfgw.teams.TeamId
import com.cwfgw.tournaments.Tournament
import java.math.BigDecimal
import java.math.RoundingMode

// Pure helpers shared between weekly-report assembly and live overlay.
// Lives in its own file so unit tests can hammer it without spinning up a
// service. Anything that needs a DB or ESPN call belongs in the service
// layer; helpers here are total functions of their inputs.

/**
 * Tournament ordering used everywhere a chronological sort is needed:
 * primarily start date, with `week` as the tiebreaker so same-date
 * multi-events (e.g. 8A / 8B) land in a stable, predictable order.
 * `week` is nullable; tournaments without one sort as less than those
 * with — fine in practice because pre-week numbering is the historical
 * default.
 */
val tournamentOrdering: Comparator<Tournament> =
    compareBy<Tournament> { it.startDate }.thenBy { it.week }

/** True when `a` strictly precedes `b` in tournament order. */
fun isBefore(
    a: Tournament,
    b: Tournament,
): Boolean = tournamentOrdering.compare(a, b) < 0

/** True when `a` precedes or equals `b` in tournament order. */
fun isOnOrBefore(
    a: Tournament,
    b: Tournament,
): Boolean = tournamentOrdering.compare(a, b) <= 0

/** [numTied] is every result row at [position] across the whole field, as [PayoutTable.tieSplitPayout] takes it. */
internal fun finishAt(
    position: Int,
    numTied: Int,
    isTeamEvent: Boolean,
): ReportCellFinish =
    ReportCellFinish(
        position = position,
        tied = PayoutTable.tiedUnits(numTied = numTied, isTeamEvent = isTeamEvent) > 1,
    )

/** The only place a finish becomes [ReportCell.positionLabel], so the label cannot disagree with the typed fact. */
internal fun ReportCellFinish.label(): String = if (tied) "T$position" else position.toString()

/** [lead] is the row whose position, score and rounds the slot shows; a team event's partners share them. */
internal data class CompetitorSlot<T>(
    val lead: T,
    val partners: List<T>,
) {
    val members: List<T> get() = listOf(lead) + partners
}

/**
 * Rows sharing a pair key become one slot where the first of them stood, adjacent or not. A null or empty
 * key never groups: it marks a golfer playing alone, which is every row outside a team event.
 */
internal fun <T> List<T>.inCompetitorSlots(pairKey: (T) -> String?): List<CompetitorSlot<T>> =
    withIndex()
        .groupBy({ (seat, row) -> slotKey(pairKey(row), seat) }, { it.value })
        .values
        .mapNotNull { members -> members.firstOrNull()?.let { lead -> CompetitorSlot(lead, members.drop(1)) } }

private fun slotKey(
    pairKey: String?,
    seat: Int,
): SlotKey = pairKey?.takeIf(String::isNotEmpty)?.let(SlotKey::Shared) ?: SlotKey.Alone(seat)

private sealed interface SlotKey {
    data class Shared(val pairKey: String) : SlotKey

    data class Alone(val seat: Int) : SlotKey
}

/**
 * Standings panel rows, sorted by `totalCash` descending and assigned a
 * 1-based rank. Ties produce sequential ranks (no joint-rank logic) —
 * matches the existing UI which prints whatever order the API returns.
 */
fun buildStandingsOrder(teams: List<ReportTeamColumn>): List<StandingsEntry> =
    teams.sortedByDescending { it.totalCash }
        .mapIndexed { index, team ->
            StandingsEntry(rank = index + 1, teamName = team.teamName)
        }

/** Cents — a side-bet payout is a terminal cash settle-up, not an intermediate split. */
private const val SIDE_BET_PAYOUT_SCALE = 2

/**
 * Empty while no team has earned in the round, which leaves every entry there without an outcome. Tie
 * detection uses `compareTo` because `BigDecimal.equals` is scale-sensitive (10 != 10.00) and the same
 * cumulative arrives at different scales depending on the source path.
 */
fun settleSideBetOutcomes(cumulativeByTeam: Map<TeamId, BigDecimal>): Map<TeamId, SideBetOutcome> {
    if (cumulativeByTeam.values.all { it.signum() == 0 }) return emptyMap()
    val highest = cumulativeByTeam.values.max()
    return cumulativeByTeam.mapValues { (_, cumulative) ->
        if (cumulative.compareTo(highest) == 0) SideBetOutcome.Won else SideBetOutcome.Lost
    }
}

/**
 * Payouts for the outcomes [settleSideBetOutcomes] decides — losers each pay `sideBetPerTeam`, winners
 * share the pool — so the two can never name different winners.
 *
 * The split stays zero-sum: the winners' shares always sum back to the
 * pool the losers paid in (see [splitPoolAmongWinners]). Dividing the pool
 * by the winner count without a rounding mode — the previous behaviour —
 * threw `ArithmeticException` on a non-terminating quotient such as a
 * 3-way tie for a $25 pool (25 / 3), surfacing as a 500 on the live report.
 */
fun pickSideBetPayouts(
    cumulativeByTeam: Map<TeamId, BigDecimal>,
    numTeams: Int,
    sideBetPerTeam: BigDecimal,
): Map<TeamId, BigDecimal> {
    val outcomes = settleSideBetOutcomes(cumulativeByTeam)
    if (outcomes.isEmpty()) return emptyMap()
    val winners = outcomes.filterValues { it == SideBetOutcome.Won }.keys
    val pool = sideBetPerTeam.multiply(BigDecimal(numTeams - winners.size))
    val winnerShares = splitPoolAmongWinners(pool, winners)
    return cumulativeByTeam.mapValues { (teamId, _) ->
        winnerShares[teamId] ?: sideBetPerTeam.negate()
    }
}

/**
 * Distribute [pool] across [winners] so the shares sum back to [pool]
 * exactly, keeping the side-bet column zero-sum. An even split hands each
 * winner the exact quotient at its natural scale; an uneven one rounds each
 * share to cents and gives the leftover to the last winner (ordered by id
 * for determinism) — the same remainder-absorption
 * [com.cwfgw.scoring.PayoutTable.splitOwnership] uses.
 */
private fun splitPoolAmongWinners(
    pool: BigDecimal,
    winners: Set<TeamId>,
): Map<TeamId, BigDecimal> {
    val winnerCount = BigDecimal(winners.size)
    if (pool.remainder(winnerCount).signum() == 0) {
        val evenShare = pool.divide(winnerCount)
        return winners.associateWith { evenShare }
    }
    val ordered = winners.sortedBy { it.value }
    val roundedShares =
        ordered.dropLast(1).map { it to pool.divide(winnerCount, SIDE_BET_PAYOUT_SCALE, RoundingMode.HALF_UP) }
    val distributed = roundedShares.fold(BigDecimal.ZERO) { total, (_, share) -> total.add(share) }
    val lastWinnerShare = pool.subtract(distributed)
    return (roundedShares + (ordered.last() to lastWinnerShare)).toMap()
}

/** Re-settles every entry from its `cumulativeEarnings`, replacing whatever `payout` and `outcome` it carried in. */
fun recomputeSideBetPayouts(
    entries: List<ReportSideBetTeamEntry>,
    numTeams: Int,
    sideBetPerTeam: BigDecimal,
): List<ReportSideBetTeamEntry> {
    val cumulativeByTeam = entries.associate { it.teamId to it.cumulativeEarnings }
    val payouts = pickSideBetPayouts(cumulativeByTeam, numTeams, sideBetPerTeam)
    val outcomes = settleSideBetOutcomes(cumulativeByTeam)
    return entries.map { it.copy(payout = payouts[it.teamId] ?: BigDecimal.ZERO, outcome = outcomes[it.teamId]) }
}

/**
 * Ties go by [teamOrder], never by arrival as a stable sort would leave them: a live overlay re-ranks a round the
 * base report already ranked.
 */
internal fun List<ReportSideBetTeamEntry>.rankedByCumulative(teamOrder: List<TeamId>): List<ReportSideBetTeamEntry> {
    val placeInTeamOrder = teamOrder.withIndex().associate { (index, teamId) -> teamId to index }
    return sortedWith(
        compareByDescending(ReportSideBetTeamEntry::cumulativeEarnings).thenBy { placeInTeamOrder[it.teamId] },
    )
}

/**
 * Trim a list of completed tournaments to those at or before a cutoff.
 * `null` cutoff returns the input unchanged; used by rankings so a
 * viewer can replay standings as of any prior week.
 */
fun filterThroughTournament(
    completed: List<Tournament>,
    through: Tournament?,
): List<Tournament> = if (through == null) completed else completed.filter { isOnOrBefore(it, through) }
