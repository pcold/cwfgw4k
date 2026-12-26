package com.cwfgw.reports

import com.cwfgw.db.TransactionContext
import com.cwfgw.espn.EspnLivePreview
import com.cwfgw.espn.EspnService
import com.cwfgw.espn.LivePreviewContext
import com.cwfgw.espn.LivePreviewError
import com.cwfgw.espn.PreviewLeaderboardEntry
import com.cwfgw.golfers.GolferId
import com.cwfgw.result.Result
import com.cwfgw.result.getOrElse
import com.cwfgw.scoring.PayoutTable
import com.cwfgw.seasons.SeasonId
import com.cwfgw.seasons.SeasonRules
import com.cwfgw.teams.RosterEntry
import com.cwfgw.teams.TeamId
import com.cwfgw.tournaments.RoundScorecard
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentId
import com.cwfgw.tournaments.TournamentStatus
import com.cwfgw.tournaments.isAutoFinalized
import io.github.oshai.kotlinlogging.KotlinLogging
import java.math.BigDecimal

private val log = KotlinLogging.logger {}

/**
 * In [overlayReport], unless the selected tournament is completed, a prior unfinalized one's live payouts roll into
 * `previous` and the season columns and the selected one's replace its cells' earnings and finish. A pull that fails
 * is skipped, keeping whatever was already overlaid; an unavailable ESPN logs at WARN.
 *
 * [requestFinalize] runs inside the read, so it must neither throw nor wait.
 */
class LiveOverlayService(
    private val espnService: EspnService,
    private val requestFinalize: (Tournament) -> Unit,
) {
    /**
     * The overlays below take what this returns rather than reading it themselves, so no transaction spans their ESPN
     * calls.
     *
     * @see EspnService.loadLivePreviewContextIn
     */
    context(ctx: TransactionContext)
    internal fun loadLivePreviewContextIn(
        seasonId: SeasonId,
        candidates: List<Tournament>,
    ): LivePreviewContext = espnService.loadLivePreviewContextIn(seasonId, candidates)

    /**
     * Fold ESPN previews for each non-completed candidate into a player-
     * rankings accumulator. Drafted golfers gain one increment + their
     * ownership-adjusted live payout per (team rostering them, projected
     * top-10), mirroring the per-cell counting [WeeklyReportService]
     * uses for completed tournaments. Unrostered top-10 leaderboard
     * entries are folded into the undrafted bucket by display name with
     * a payout computed from [PayoutTable.tieSplitPayout] so the live
     * and persisted paths share a single payout shape. Per-tournament
     * preview failures are logged and skipped — the operator sees the
     * locked-in numbers rather than an error banner.
     */
    internal suspend fun overlayPlayerRankings(
        previewCtx: LivePreviewContext,
        base: PlayerRankingsAcc,
        candidates: List<Tournament>,
        rules: SeasonRules,
    ): PlayerRankingsAcc =
        candidates.sortedWith(tournamentOrdering).fold(base) { acc, tournament ->
            val matched =
                fetchPreviewOrLog(previewCtx, tournament, "player rankings live overlay ${tournament.name}")
                    ?: return@fold acc
            foldLivePlayerRankings(acc, matched, rules)
        }

    /**
     * Overlay live data onto the rankings response. Each non-completed
     * candidate tournament adds a new column to the per-team series
     * (with a ` *` suffix in the tournament-name label) and updates
     * cumulative side-bet totals + each team's live weekly.
     */
    internal suspend fun overlayRankings(
        previewCtx: LivePreviewContext,
        baseRankings: Rankings,
        liveCandidates: List<Tournament>,
        ctx: RankingsContext,
    ): Rankings =
        liveCandidates.fold(baseRankings to ctx) { (rankings, rollingCtx), tournament ->
            tryOverlayCandidate(previewCtx, rankings, tournament, rollingCtx) ?: (rankings to rollingCtx)
        }.first

    internal suspend fun tryOverlayCandidate(
        previewCtx: LivePreviewContext,
        rankings: Rankings,
        tournament: Tournament,
        ctx: RankingsContext,
    ): Pair<Rankings, RankingsContext>? {
        val matched =
            fetchPreviewOrLog(previewCtx, tournament, "rankings live overlay ${tournament.name}")
                ?: return null
        return overlayLiveRankings(rankings, tournament, matched, ctx)
    }

    /**
     * Overlay live data onto a single-tournament report. Walks
     * `priorNonCompleted` chronologically (each prior live tournament
     * adds to the running zero-sum total carried into `previous`); then
     * if the selected tournament is itself not yet completed, overlays
     * the projected ESPN leaderboard onto the report's cells.
     */
    internal suspend fun overlayReport(
        previewCtx: LivePreviewContext,
        baseReport: WeeklyReport,
        rules: SeasonRules,
        priorNonCompleted: List<Tournament>,
        selectedTournament: Tournament,
        tournamentId: TournamentId,
    ): WeeklyReport {
        // Finalized tournaments are immutable from the report's perspective;
        // hitting ESPN can't change the numbers and just costs latency / quota.
        if (selectedTournament.status == TournamentStatus.Completed) return baseReport

        val withPrior =
            priorNonCompleted.sortedWith(tournamentOrdering)
                .fold(baseReport) { acc, prior ->
                    val matched =
                        fetchPreviewOrLog(previewCtx, prior, "prior live overlay")
                            ?: return@fold acc
                    overlayPriorLivePreview(acc, matched, rules)
                }

        return when (val selected = previewAndRequestFinalize(previewCtx, selectedTournament)) {
            is Result.Ok -> mergeLiveData(withPrior, listOf(selected.value), rules)
            is Result.Err -> {
                logIfUnavailable(selected.error, "live overlay $tournamentId")
                when (val error = selected.error) {
                    is LivePreviewError.NotStarted -> withPrior.withAwaitingTeeOff(error.field, error.fieldGolferIds)
                    LivePreviewError.NoMatchingEvent, is LivePreviewError.EspnUnavailable -> withPrior
                }
            }
        }
    }

    /**
     * A separate read from the report's, so a card can be a refresh ahead of the row it was opened from, or behind it
     * when another instance answers. Requests no finalize: that is left to the report's reads.
     */
    internal suspend fun overlayScorecards(
        previewCtx: LivePreviewContext,
        stored: List<RoundScorecard>,
        tournament: Tournament,
        key: ScorecardKey,
    ): List<RoundScorecard> =
        when (val preview = espnService.previewForTournament(previewCtx, tournament)) {
            is Result.Ok -> preview.value.leaderboard.scorecardsOf(key)
            is Result.Err -> {
                logIfUnavailable(preview.error, "scorecard live overlay ${tournament.id}")
                when (val error = preview.error) {
                    is LivePreviewError.NotStarted ->
                        if (error.field.isEmpty()) stored else error.field.scorecardsOf(key)
                    LivePreviewError.NoMatchingEvent, is LivePreviewError.EspnUnavailable -> stored
                }
            }
        }

    private suspend fun fetchPreviewOrLog(
        previewCtx: LivePreviewContext,
        tournament: Tournament,
        context: String,
    ): EspnLivePreview? =
        previewAndRequestFinalize(previewCtx, tournament).getOrElse { error ->
            logIfUnavailable(error, context)
            null
        }

    private suspend fun previewAndRequestFinalize(
        previewCtx: LivePreviewContext,
        tournament: Tournament,
    ): Result<EspnLivePreview, LivePreviewError> {
        val preview = espnService.previewForTournament(previewCtx, tournament)
        val isOver =
            when (preview) {
                is Result.Ok -> preview.value.completed
                is Result.Err -> (preview.error as? LivePreviewError.NotStarted)?.completed == true
            }
        val isNext = previewCtx.unfinalizedTournaments.none { it.startDate < tournament.startDate }
        if (isOver && isNext && tournament.isAutoFinalized) requestFinalize(tournament)
        return preview
    }

    private fun logIfUnavailable(
        error: LivePreviewError,
        context: String,
    ) {
        when (error) {
            LivePreviewError.NoMatchingEvent, is LivePreviewError.NotStarted -> Unit
            is LivePreviewError.EspnUnavailable -> log.warn { "$context: ESPN preview failed: ${error.cause}" }
        }
    }
}

/**
 * A field nobody has teed off pays nothing, so only its leaderboard and who is in it are shown, and [WeeklyReport.live]
 * is left as is. ESPN can match the event before it lists a field; the persisted rows are then the only leaderboard.
 */
private fun WeeklyReport.withAwaitingTeeOff(
    field: List<PreviewLeaderboardEntry>,
    fieldGolferIds: Set<GolferId>,
): WeeklyReport =
    copy(
        teams =
            teams.map { team ->
                team.copy(cells = team.cells.map { cell -> cell.copy(inField = cell.golferId in fieldGolferIds) })
            },
        awaitingTeeOff = true,
        liveLeaderboard = if (field.isEmpty()) liveLeaderboard else buildLiveLeaderboard(field),
    )

/**
 * Carrier for the data [LiveOverlayService.overlayRankings] needs to
 * fold a live tournament into existing rankings: rosters (to apply
 * live earnings × ownership), the rules, the per-round side-bet
 * snapshots, and team count. The snapshots evolve across iterations
 * — one round's cumulative grows as each candidate's live earnings
 * land — so the context is returned alongside the updated rankings
 * and threaded into the next iteration.
 */
internal data class RankingsContext(
    val allRosters: List<RosterEntry>,
    val rules: SeasonRules,
    val sideBetPerRound: List<SideBetRoundSnapshot>,
    val numTeams: Int,
)

/**
 * Add a prior tournament's live preview totals to the report's
 * `previous` (zero-sum across teams) and bump per-cell season
 * aggregates. Does NOT touch per-cell `earnings` — those belong to the
 * selected tournament. Recomputes side-bet detail with the live data
 * folded in.
 */
internal fun overlayPriorLivePreview(
    report: WeeklyReport,
    preview: EspnLivePreview,
    rules: SeasonRules,
): WeeklyReport {
    val numTeams = report.teams.size
    if (numTeams == 0) return report

    val totalPot = preview.teams.fold(BigDecimal.ZERO) { acc, team -> acc.add(team.topTenEarnings) }
    val zeroSumByTeam =
        preview.teams.associate { team ->
            team.teamId to team.topTenEarnings.multiply(BigDecimal(numTeams)).subtract(totalPot)
        }
    val golferPayouts: Map<Pair<TeamId, GolferId>, Pair<BigDecimal, Int>> =
        preview.teams.flatMap { team ->
            team.golferScores.map { score -> (team.teamId to score.golferId) to (score.payout to score.position) }
        }.toMap()

    val updatedTeams = report.teams.map { team -> bumpPriorTeamCells(team, zeroSumByTeam, golferPayouts) }
    val updatedSideBetDetail =
        updateSideBetDetailWith(
            sideBetDetail = report.sideBetDetail,
            teams = updatedTeams,
            earningsLookup = { teamId, golferId -> golferPayouts[teamId to golferId]?.first ?: BigDecimal.ZERO },
            numTeams = numTeams,
            sideBetPerTeam = rules.sideBetAmount,
        )
    val sideBetTotals = aggregateSideBetTotals(updatedSideBetDetail)
    val finalTeams =
        updatedTeams.map { team ->
            val newSideBets = sideBetTotals[team.teamId] ?: BigDecimal.ZERO
            team.copy(sideBets = newSideBets, totalCash = team.subtotal.add(newSideBets))
        }

    return report.copy(
        teams = finalTeams,
        sideBetDetail = updatedSideBetDetail,
        standingsOrder = buildStandingsOrder(finalTeams),
        live = true,
    )
}

private fun bumpPriorTeamCells(
    team: ReportTeamColumn,
    zeroSumByTeam: Map<TeamId, BigDecimal>,
    golferPayouts: Map<Pair<TeamId, GolferId>, Pair<BigDecimal, Int>>,
): ReportTeamColumn {
    val priorWeekly = zeroSumByTeam[team.teamId] ?: BigDecimal.ZERO
    val newPrevious = team.previous.add(priorWeekly)
    val newSubtotal = newPrevious.add(team.weeklyTotal)

    val cellPayouts = team.cells.map { cell -> cell.golferId?.let { golferPayouts[team.teamId to it]?.first } }
    val updatedCells =
        team.cells.zip(cellPayouts) { cell, payout ->
            if (payout == null) {
                cell
            } else {
                cell.copy(seasonEarnings = cell.seasonEarnings.add(payout), seasonTopTens = cell.seasonTopTens + 1)
            }
        }
    val addedPayouts = cellPayouts.filterNotNull()

    return team.copy(
        previous = newPrevious,
        subtotal = newSubtotal,
        totalCash = newSubtotal.add(team.sideBets),
        cells = updatedCells,
        topTenCount = team.topTenCount + addedPayouts.size,
        topTenMoney = team.topTenMoney.add(addedPayouts.fold(BigDecimal.ZERO, BigDecimal::add)),
    )
}

/**
 * Replace per-cell tournament data with live projected payouts and
 * recompute weekly / subtotal / total cash. Also surfaces the live
 * leaderboard for the scoreboard view and rebuilds the undrafted
 * top-10s from it.
 */
internal fun mergeLiveData(
    report: WeeklyReport,
    previews: List<EspnLivePreview>,
    rules: SeasonRules,
): WeeklyReport {
    val liveData = previews.firstOrNull() ?: return report
    val livePayout = livePayoutMap(liveData)

    val numTeams = report.teams.size
    val phase1 = report.teams.map { team -> overlayTeamCells(team, livePayout, liveData.fieldGolferIds) }
    val totalPot = phase1.fold(BigDecimal.ZERO) { acc, snapshot -> acc.add(snapshot.weeklyTopTenEarnings) }
    val liveSideBetDetail =
        updateSideBetDetailWith(
            sideBetDetail = report.sideBetDetail,
            teams = phase1.map { it.team },
            earningsLookup = { teamId, golferId -> livePayout[teamId to golferId]?.payout ?: BigDecimal.ZERO },
            numTeams = numTeams,
            sideBetPerTeam = rules.sideBetAmount,
        )
    val liveSideBetTotals = aggregateSideBetTotals(liveSideBetDetail)
    val finalTeams = phase1.map { it.toFinalTeam(numTeams, totalPot, liveSideBetTotals) }
    val updatedUndrafted = buildUndraftedFromLeaderboard(liveData, rules)

    return report.copy(
        teams = finalTeams,
        undraftedTopTens = updatedUndrafted,
        sideBetDetail = liveSideBetDetail,
        standingsOrder = buildStandingsOrder(finalTeams),
        live = true,
        liveLeaderboard = buildLiveLeaderboard(liveData.leaderboard),
    )
}

/**
 * Fold one live tournament into running rankings. Updates each round's
 * cumulative side-bet totals with the live golfer earnings (× ownership
 * pct), recomputes side-bet payouts from the new totals, and bumps
 * each team's `subtotal` / `series` by their projected live weekly +/-.
 * The matched-tournament name gets a ` *` suffix on the chart label so
 * the UI can distinguish projected from finalized columns.
 */
internal fun overlayLiveRankings(
    baseRankings: Rankings,
    tournament: Tournament,
    preview: EspnLivePreview,
    ctx: RankingsContext,
): Pair<Rankings, RankingsContext> {
    val numTeams = ctx.numTeams
    val totalPot = preview.teams.fold(BigDecimal.ZERO) { acc, team -> acc.add(team.topTenEarnings) }
    val liveWeekly =
        preview.teams.associate { team ->
            team.teamId to team.topTenEarnings.multiply(BigDecimal(numTeams)).subtract(totalPot)
        }
    val liveByGolfer: Map<Pair<TeamId, GolferId>, BigDecimal> =
        preview.teams.flatMap { team -> team.golferScores.map { (team.teamId to it.golferId) to it.payout } }.toMap()

    val updatedSnapshots = ctx.sideBetPerRound.map { snapshot -> snapshot.foldLive(ctx.allRosters, liveByGolfer) }
    val recomputedSnapshots =
        updatedSnapshots.map { snapshot ->
            snapshot.copy(
                payouts = pickSideBetPayouts(snapshot.teamCumulativeEarnings, numTeams, ctx.rules.sideBetAmount),
            )
        }
    val newSideBets = aggregateRoundPayouts(recomputedSnapshots)
    val updatedTeams =
        baseRankings.teams
            .map { it.applyLive(liveWeekly, newSideBets) }
            .sortedByDescending { it.totalCash }

    val updatedRankings =
        baseRankings.copy(
            teams = updatedTeams,
            weeks = baseRankings.weeks + tournament.week.orEmpty(),
            tournamentNames = baseRankings.tournamentNames + "${preview.espnName} *",
            live = true,
        )
    return updatedRankings to ctx.copy(sideBetPerRound = recomputedSnapshots)
}

private fun SideBetRoundSnapshot.foldLive(
    allRosters: List<RosterEntry>,
    liveByGolfer: Map<Pair<TeamId, GolferId>, BigDecimal>,
): SideBetRoundSnapshot {
    val updated =
        allRosters.filter { it.draftRound == round }.fold(teamCumulativeEarnings) { acc, entry ->
            val live = liveByGolfer[entry.teamId to entry.golferId] ?: return@fold acc
            if (live.signum() == 0) {
                acc
            } else {
                acc + (entry.teamId to (acc[entry.teamId] ?: BigDecimal.ZERO).add(live))
            }
        }
    return copy(teamCumulativeEarnings = updated)
}

private fun aggregateRoundPayouts(snapshots: List<SideBetRoundSnapshot>): Map<TeamId, BigDecimal> =
    snapshots
        .flatMap { snap -> snap.payouts.entries.map { it.key to it.value } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, amounts) -> amounts.fold(BigDecimal.ZERO, BigDecimal::add) }

private fun TeamRanking.applyLive(
    liveWeekly: Map<TeamId, BigDecimal>,
    newSideBets: Map<TeamId, BigDecimal>,
): TeamRanking {
    val live = liveWeekly[teamId] ?: BigDecimal.ZERO
    val sideBets = newSideBets[teamId] ?: BigDecimal.ZERO
    val newSubtotal = subtotal.add(live)
    val newTotal = newSubtotal.add(sideBets)
    return copy(
        subtotal = newSubtotal,
        sideBets = sideBets,
        totalCash = newTotal,
        series = series + newTotal,
    )
}

private fun livePayoutMap(liveData: EspnLivePreview): Map<Pair<TeamId, GolferId>, LiveCellInputs> =
    liveData.teams.flatMap { team ->
        team.golferScores.map { score ->
            (team.teamId to score.golferId) to
                LiveCellInputs(
                    payout = score.payout,
                    finish =
                        finishAt(
                            position = score.position,
                            numTied = score.numTied,
                            isTeamEvent = liveData.isTeamEvent,
                        ),
                )
        }
    }.toMap()

private fun TeamPhase1.toFinalTeam(
    numTeams: Int,
    totalPot: BigDecimal,
    liveSideBetTotals: Map<TeamId, BigDecimal>,
): ReportTeamColumn {
    val sideBets =
        if (liveSideBetTotals.isNotEmpty()) {
            liveSideBetTotals[team.teamId] ?: BigDecimal.ZERO
        } else {
            originalSideBets
        }
    val weeklyTotal = weeklyTopTenEarnings.multiply(BigDecimal(numTeams)).subtract(totalPot)
    val subtotal = previous.add(weeklyTotal)
    return team.copy(
        weeklyTotal = weeklyTotal,
        subtotal = subtotal,
        sideBets = sideBets,
        totalCash = subtotal.add(sideBets),
    )
}

/** Per-team snapshot computed in phase 1 of [mergeLiveData] — feeds phase 2 (recomputed totals + side bets). */
private data class TeamPhase1(
    val team: ReportTeamColumn,
    val weeklyTopTenEarnings: BigDecimal,
    val previous: BigDecimal,
    val originalSideBets: BigDecimal,
)

/** What the live preview tells us about one (team, golfer) pairing — payout + ESPN finish. */
private data class LiveCellInputs(
    val payout: BigDecimal,
    val finish: ReportCellFinish,
)

private fun overlayTeamCells(
    team: ReportTeamColumn,
    livePayout: Map<Pair<TeamId, GolferId>, LiveCellInputs>,
    fieldGolferIds: Set<GolferId>,
): TeamPhase1 {
    val updatedCells =
        team.cells.map { cell ->
            val live = cell.golferId?.let { livePayout[team.teamId to it] }
            val inField = cell.golferId in fieldGolferIds
            if (live == null) {
                cell.copy(earnings = BigDecimal.ZERO, inField = inField)
            } else {
                cell.copy(
                    inField = inField,
                    earnings = live.payout,
                    positionLabel = live.finish.label(),
                    finish = live.finish,
                    seasonEarnings = cell.seasonEarnings.add(live.payout),
                    seasonTopTens = cell.seasonTopTens + 1,
                )
            }
        }
    val weeklyTopTens = updatedCells.fold(BigDecimal.ZERO) { acc, cell -> acc.add(cell.earnings) }
    // Per-cell seasonEarnings/seasonTopTens already include the live hit, so
    // the team totals follow from a sum over cells.
    val liveTopTenCount = updatedCells.sumOf { it.seasonTopTens }
    val liveTopTenMoney = updatedCells.fold(BigDecimal.ZERO) { acc, cell -> acc.add(cell.seasonEarnings) }
    return TeamPhase1(
        team =
            team.copy(
                cells = updatedCells,
                topTenEarnings = weeklyTopTens,
                topTenCount = liveTopTenCount,
                topTenMoney = liveTopTenMoney,
            ),
        weeklyTopTenEarnings = weeklyTopTens,
        previous = team.previous,
        originalSideBets = team.sideBets,
    )
}

internal fun buildLiveLeaderboard(leaderboard: List<PreviewLeaderboardEntry>): List<LiveLeaderboardEntry> {
    val scorecardKeys = leaderboard.scorecardKeys()
    return leaderboard
        .sortedWith(compareBy(nullsLast()) { it.position })
        .inCompetitorSlots(PreviewLeaderboardEntry::pairKey)
        .map { slot ->
            LiveLeaderboardEntry(
                position = slot.lead.position,
                scoreToPar = slot.lead.scoreToPar,
                players = slot.members.map { LeaderboardPlayer(name = it.name, teamNames = it.teamNames) },
                roundScores = slot.lead.roundScores,
                totalStrokes = slot.lead.totalStrokes,
                scorecardKey = scorecardKeys[slot.lead.espnId].takeIf { slot.lead.scorecards.isNotEmpty() },
                currentRound = slot.lead.currentRound,
            )
        }
}

/**
 * By ESPN competitor id. Two team partners sent by surname alone can match one golfer, whose id then names neither
 * row's card. Such a row takes its pair key, since a surname-only partner's ESPN id is never stored.
 */
private fun List<PreviewLeaderboardEntry>.scorecardKeys(): Map<String, ScorecardKey> {
    val competitorsByGolfer = groupingBy { it.golferId }.eachCount()
    return associate { entry ->
        val ownGolferId = entry.golferId?.takeIf { competitorsByGolfer[it] == 1 }
        entry.espnId to (ownGolferId?.let(::ScorecardKey) ?: ScorecardKey(entry.pairKey ?: entry.espnId))
    }
}

private fun List<PreviewLeaderboardEntry>.scorecardsOf(key: ScorecardKey): List<RoundScorecard> {
    val scorecardKeys = scorecardKeys()
    return firstOrNull { scorecardKeys[it.espnId] == key }?.scorecards.orEmpty()
}

internal fun buildUndraftedFromLeaderboard(
    liveData: EspnLivePreview,
    rules: SeasonRules,
): List<UndraftedGolfer> {
    val tiedAtPosition = liveData.leaderboard.tiesByPosition()
    return liveData.leaderboard
        .filterNot { it.rostered }
        .mapNotNull { entry -> entry.position?.takeIf { it <= TOP_TEN }?.let { position -> entry.name to position } }
        .sortedBy { (_, position) -> position }
        .map { (name, position) ->
            val numTied = tiedAtPosition[position] ?: 1
            val payout =
                PayoutTable.tieSplitPayout(
                    position = position,
                    numTied = numTied,
                    multiplier = liveData.payoutMultiplier,
                    rules = rules,
                    isTeamEvent = liveData.isTeamEvent,
                )
            UndraftedGolfer(name = name, payout = payout)
        }
}

private fun List<PreviewLeaderboardEntry>.tiesByPosition(): Map<Int, Int> =
    mapNotNull { it.position }.groupingBy { it }.eachCount()

/**
 * Walk the existing side-bet detail rounds, fold the supplied live
 * earnings into each team's cumulative, and recompute payouts. Lets
 * both the prior-overlay and the in-progress overlay share the same
 * winner-picking logic.
 */
internal fun updateSideBetDetailWith(
    sideBetDetail: List<ReportSideBetRound>,
    teams: List<ReportTeamColumn>,
    earningsLookup: (TeamId, GolferId) -> BigDecimal,
    numTeams: Int,
    sideBetPerTeam: BigDecimal,
): List<ReportSideBetRound> =
    sideBetDetail.map { round ->
        val updatedEntries =
            round.teams.map { entry ->
                val cell =
                    teams.firstOrNull { it.teamId == entry.teamId }
                        ?.cells?.firstOrNull { it.round == round.round }
                val gid = cell?.golferId
                val liveEarnings = if (gid == null) BigDecimal.ZERO else earningsLookup(entry.teamId, gid)
                entry.copy(cumulativeEarnings = entry.cumulativeEarnings.add(liveEarnings))
            }
        val settledEntries = recomputeSideBetPayouts(updatedEntries, numTeams, sideBetPerTeam)
        round.copy(teams = settledEntries.rankedByCumulative(teams.map(ReportTeamColumn::teamId)))
    }

internal fun aggregateSideBetTotals(sideBetDetail: List<ReportSideBetRound>): Map<TeamId, BigDecimal> =
    sideBetDetail
        .flatMap { round -> round.teams.map { it.teamId to it.payout } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, payouts) -> payouts.fold(BigDecimal.ZERO, BigDecimal::add) }

private const val TOP_TEN = 10

internal fun foldLivePlayerRankings(
    acc: PlayerRankingsAcc,
    preview: EspnLivePreview,
    rules: SeasonRules,
): PlayerRankingsAcc {
    val drafted = acc.drafted.toMutableMap()
    preview.teams.flatMap { it.golferScores }.forEach { golferScore ->
        val existing = drafted[golferScore.golferId] ?: DraftedAgg(topTens = 0, totalEarnings = BigDecimal.ZERO)
        drafted[golferScore.golferId] =
            existing.copy(
                topTens = existing.topTens + 1,
                totalEarnings = existing.totalEarnings.add(golferScore.payout),
            )
    }

    val undrafted = acc.undrafted.toMutableMap()
    val tiedAtPosition = preview.leaderboard.tiesByPosition()
    preview.leaderboard.forEach { entry ->
        liveUndraftedPayout(entry, preview, rules, tiedAtPosition)?.let { payout ->
            val existing = undrafted[entry.name] ?: UndraftedAgg(topTens = 0, totalEarnings = BigDecimal.ZERO)
            undrafted[entry.name] = existing.withLiveTopTen(entry.golferId, payout)
        }
    }

    return acc.copy(
        drafted = drafted.toMap(),
        undrafted = undrafted.toMap(),
        eventsPlayed = acc.eventsPlayed.withLiveField(preview.leaderboard),
        live = true,
    )
}

private fun UndraftedAgg.withLiveTopTen(golferId: GolferId?, payout: BigDecimal): UndraftedAgg =
    copy(
        topTens = topTens + 1,
        totalEarnings = totalEarnings.add(payout),
        golferIds = golferIds + listOfNotNull(golferId),
        unlinkedEvents = if (golferId == null) unlinkedEvents + 1 else unlinkedEvents,
    )

/** One more event for each golfer on the leaderboard, cut or yet to tee off alike. */
private fun Map<GolferId, Int>.withLiveField(leaderboard: List<PreviewLeaderboardEntry>): Map<GolferId, Int> {
    val inField = leaderboard.mapNotNull(PreviewLeaderboardEntry::golferId).toSet()
    return this + inField.associateWith { golferId -> getOrDefault(golferId, 0) + 1 }
}

/**
 * Per-leaderboard-entry payout contribution for the live undrafted
 * branch, or null when the entry doesn't qualify (rostered or outside
 * the top-10). Pulled out of [foldLivePlayerRankings] so the loop body
 * stays linear instead of a stack of `continue` early exits.
 */
private fun liveUndraftedPayout(
    entry: PreviewLeaderboardEntry,
    preview: EspnLivePreview,
    rules: SeasonRules,
    tiedAtPosition: Map<Int, Int>,
): BigDecimal? {
    if (entry.rostered) return null
    val position = entry.position ?: return null
    if (position > TOP_TEN) return null
    val numTied = tiedAtPosition[position] ?: 1
    return PayoutTable.tieSplitPayout(
        position = position,
        numTied = numTied,
        multiplier = preview.payoutMultiplier,
        rules = rules,
        isTeamEvent = preview.isTeamEvent,
    )
}
