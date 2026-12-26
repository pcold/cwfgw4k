package com.cwfgw.reports

import com.cwfgw.db.TransactionContext
import com.cwfgw.db.Transactor
import com.cwfgw.espn.LivePreviewContext
import com.cwfgw.golfers.Golfer
import com.cwfgw.golfers.GolferId
import com.cwfgw.golfers.GolferRepository
import com.cwfgw.leagues.LeagueId
import com.cwfgw.result.Result
import com.cwfgw.result.getOrElse
import com.cwfgw.scoring.FantasyScore
import com.cwfgw.scoring.PayoutTable
import com.cwfgw.scoring.ScoringRepository
import com.cwfgw.seasons.SeasonId
import com.cwfgw.seasons.SeasonRepository
import com.cwfgw.seasons.SeasonRules
import com.cwfgw.teams.RosterEntry
import com.cwfgw.teams.Team
import com.cwfgw.teams.TeamId
import com.cwfgw.teams.TeamRepository
import com.cwfgw.tournaments.ESPN_SCHEDULE_ZONE
import com.cwfgw.tournaments.GolferFinish
import com.cwfgw.tournaments.RoundScorecard
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentFilter
import com.cwfgw.tournaments.TournamentId
import com.cwfgw.tournaments.TournamentRepository
import com.cwfgw.tournaments.TournamentResult
import com.cwfgw.tournaments.TournamentStatus
import com.cwfgw.tournaments.findEarlierUnfinalized
import com.cwfgw.tournaments.isAutoFinalized
import com.cwfgw.tournaments.isLiveOverlayCandidate
import com.cwfgw.tournaments.liveOverlayWindowEnd
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Builds the operator-facing weekly report — the 13-column × 8-round grid
 * the league has used for years, plus the surrounding totals (weekly +/-,
 * standings, side-bet detail, undrafted top-10s). The non-live variant
 * snapshots whatever's currently in the DB; the live overlay merges
 * in-progress ESPN scoreboard data on top.
 *
 * Each public report method pre-loads its inputs inside one
 * `tx.read { … }` block before running the pure assembly + optional live
 * overlay. That's a deliberate departure from the usual "compose
 * services" shape — calling another service mid-gather would let each
 * sub-call open its own pool checkout, which is exactly the per-request
 * connection-borrow churn the May 10 cold-start wedge surfaced. Reading
 * everything from repositories under one `tx.read` collapses that to one
 * Hikari validation per request and gives Postgres-MVCC snapshot
 * consistency across the gathered data for free. The pattern mirrors
 * [com.cwfgw.scoring.ScoringService] / [com.cwfgw.admin.AdminService].
 */
class WeeklyReportService(
    private val seasonRepository: SeasonRepository,
    private val tournamentRepository: TournamentRepository,
    private val teamRepository: TeamRepository,
    private val golferRepository: GolferRepository,
    private val scoringRepository: ScoringRepository,
    private val liveOverlayService: LiveOverlayService,
    private val tx: Transactor,
) {
    /**
     * False lets the route cache a `live` read of [seasonId] as a non-live one. A tournament from another season
     * escapes it, since [getReport] and the rankings' `through` don't check one against [seasonId].
     */
    suspend fun hasLiveCandidate(seasonId: SeasonId): Boolean {
        val today = LocalDate.now(ESPN_SCHEDULE_ZONE)
        return tx.get { findLiveOverlayCandidatesIn(seasonId, today) }.isNotEmpty()
    }

    /**
     * Render the report as of one specific tournament. Loads everything the
     * pure assembly needs in one pass and hands it to [assembleWeeklyReport].
     * Cross-season tournament references would be a programmer error in the
     * route layer, not a user-facing failure mode, so we don't validate the
     * tournament's seasonId against the requested seasonId here.
     */
    suspend fun getReport(
        seasonId: SeasonId,
        tournamentId: TournamentId,
        live: Boolean = false,
    ): Result<WeeklyReport, ReportError> {
        val today = LocalDate.now(ESPN_SCHEDULE_ZONE)
        val prepared =
            gatherReport(seasonId, tournamentId, live = live, today = today)
                .getOrElse { return Result.Err(it) }
        val overlay = prepared.overlay ?: return Result.Ok(prepared.baseReport)
        return Result.Ok(
            liveOverlayService.overlayReport(
                previewCtx = overlay.previewCtx,
                baseReport = prepared.baseReport,
                rules = prepared.rules,
                priorNonCompleted = overlay.candidates,
                selectedTournament = prepared.tournament,
                tournamentId = tournamentId,
            ),
        )
    }

    private suspend fun gatherReport(
        seasonId: SeasonId,
        tournamentId: TournamentId,
        live: Boolean,
        today: LocalDate,
    ): Result<ReportPrepared, ReportError> =
        tx.read {
            seasonRepository.findById(seasonId)
                ?: return@read Result.Err(ReportError.SeasonNotFound(seasonId))
            val tournament =
                tournamentRepository.findById(tournamentId)
                    ?: return@read Result.Err(ReportError.TournamentNotFound(tournamentId))
            val rules = seasonRepository.getRules(seasonId) ?: SeasonRules.defaults()
            val teams = teamRepository.findBySeason(seasonId)
            val results = tournamentRepository.getResults(tournamentId)
            val golfersWithScorecards = tournamentRepository.findGolfersWithScorecards(tournamentId)
            val allGolfers = golferRepository.findAll(search = null)
            val scores = scoringRepository.getScores(seasonId, tournamentId)
            val throughTournaments = filterThroughTournament(findCompletedIn(seasonId), tournament)
            val allRosters = teamRepository.findRostersBySeason(seasonId)
            val throughScores = scoringRepository.getScoresBySeason(seasonId, throughTournaments.map { it.id })
            val inputs =
                WeeklyReportInputs(
                    rules = rules,
                    teams = teams,
                    tournament = tournament,
                    results = results,
                    golfersWithScorecards = golfersWithScorecards,
                    allGolfers = allGolfers,
                    scores = scores,
                    throughTournaments = throughTournaments,
                    allRosters = allRosters,
                    throughScores = throughScores,
                )
            val liveEligible = tournament.isLiveOverlayCandidate(today)
            Result.Ok(
                ReportPrepared(
                    baseReport =
                        assembleWeeklyReport(inputs).copy(
                            liveEligible = liveEligible,
                            awaitsAdminFinalize =
                                !tournament.isAutoFinalized &&
                                    tournamentRepository.findEarlierUnfinalized(tournament).isEmpty(),
                        ),
                    tournament = tournament,
                    rules = rules,
                    overlay = if (live && liveEligible) reportOverlayIn(seasonId, tournament, today) else null,
                ),
            )
        }

    context(ctx: TransactionContext)
    private fun reportOverlayIn(
        seasonId: SeasonId,
        selected: Tournament,
        today: LocalDate,
    ): PreparedOverlay {
        val priorLive =
            findLiveOverlayCandidatesIn(seasonId, today).filter { candidate -> isBefore(candidate, selected) }
        return PreparedOverlay(
            candidates = priorLive,
            previewCtx = liveOverlayService.loadLivePreviewContextIn(seasonId, priorLive + selected),
        )
    }

    /**
     * The card behind [LiveLeaderboardEntry.scorecardKey], in round order. [live] must be what the row's report was
     * read with, since a live row's card is not stored until its event is finalized. A key no row has reads as no card.
     */
    suspend fun getScorecards(
        seasonId: SeasonId,
        tournamentId: TournamentId,
        key: ScorecardKey,
        live: Boolean = false,
    ): Result<List<RoundScorecard>, ReportError> {
        val today = LocalDate.now(ESPN_SCHEDULE_ZONE)
        val prepared =
            gatherScorecards(seasonId, tournamentId, key, live = live, today = today)
                .getOrElse { return Result.Err(it) }
        val previewCtx = prepared.previewCtx ?: return Result.Ok(prepared.stored)
        return Result.Ok(
            liveOverlayService.overlayScorecards(previewCtx, prepared.stored, prepared.tournament, key),
        )
    }

    private suspend fun gatherScorecards(
        seasonId: SeasonId,
        tournamentId: TournamentId,
        key: ScorecardKey,
        live: Boolean,
        today: LocalDate,
    ): Result<ScorecardsPrepared, ReportError> =
        tx.read {
            seasonRepository.findById(seasonId)
                ?: return@read Result.Err(ReportError.SeasonNotFound(seasonId))
            val tournament =
                tournamentRepository.findById(tournamentId)
                    ?: return@read Result.Err(ReportError.TournamentNotFound(tournamentId))
            val overlays = live && tournament.isLiveOverlayCandidate(today)
            // An ESPN id or a pair key is from a live row, whose golfers finalize may have created since.
            val golferId = key.golferId ?: golferRepository.findByPgaPlayerId(key.value)?.id
            Result.Ok(
                ScorecardsPrepared(
                    stored =
                        golferId?.let { tournamentRepository.getScorecards(tournamentId, it) }
                            ?: tournamentRepository.getPairScorecards(tournamentId, key.value),
                    tournament = tournament,
                    previewCtx =
                        if (overlays) {
                            liveOverlayService.loadLivePreviewContextIn(seasonId, listOf(tournament))
                        } else {
                            null
                        },
                ),
            )
        }

    /**
     * Season-aggregate report: same wire shape as [getReport] but every
     * column rolls up across every completed tournament. [ReportScope.Season]
     * tells the UI which of the two it has; the "tournament" info block is
     * an id-less placeholder. Never live: the All Tournaments rollups count
     * finalized results alone.
     */
    suspend fun getSeasonReport(seasonId: SeasonId): Result<WeeklyReport, ReportError> =
        tx.read {
            seasonRepository.findById(seasonId)
                ?: return@read Result.Err(ReportError.SeasonNotFound(seasonId))
            val rules = seasonRepository.getRules(seasonId) ?: SeasonRules.defaults()
            val teams = teamRepository.findBySeason(seasonId)
            val allGolfers = golferRepository.findAll(search = null)
            val completed = findCompletedIn(seasonId)
            val completedIds = completed.map { it.id }
            val allRosters = teamRepository.findRostersBySeason(seasonId)
            val allScores = scoringRepository.getScoresBySeason(seasonId, completedIds)
            val allResults = tournamentRepository.getResultsByTournaments(completedIds)
            val inputs =
                SeasonReportInputs(
                    rules = rules,
                    teams = teams,
                    allGolfers = allGolfers,
                    completed = completed,
                    allRosters = allRosters,
                    allScores = allScores,
                    allResults = allResults,
                )
            Result.Ok(assembleSeasonReport(inputs))
        }

    /**
     * Cumulative team rankings with per-tournament series for the line
     * chart. `through` optionally trims the included tournaments to those
     * at or before a cutoff event so an operator can replay standings as
     * of any past week. Live only with a `through`; without one this is an
     * All Tournaments rollup, as [getSeasonReport] is.
     */
    suspend fun getRankings(
        seasonId: SeasonId,
        throughTournamentId: TournamentId? = null,
        live: Boolean = false,
    ): Result<Rankings, ReportError> {
        val today = LocalDate.now(ESPN_SCHEDULE_ZONE)
        val prepared =
            gatherRankings(seasonId, throughTournamentId, live = live, today = today)
                .getOrElse { return Result.Err(it) }
        val overlay = prepared.overlay ?: return Result.Ok(prepared.baseRankings)
        return Result.Ok(
            liveOverlayService.overlayRankings(
                overlay.previewCtx,
                prepared.baseRankings,
                overlay.candidates,
                prepared.rankingsContext,
            ),
        )
    }

    private suspend fun gatherRankings(
        seasonId: SeasonId,
        throughTournamentId: TournamentId?,
        live: Boolean,
        today: LocalDate,
    ): Result<RankingsPrepared, ReportError> =
        tx.read {
            seasonRepository.findById(seasonId)
                ?: return@read Result.Err(ReportError.SeasonNotFound(seasonId))
            val through =
                throughTournamentId?.let { id ->
                    tournamentRepository.findById(id)
                        ?: return@read Result.Err(ReportError.TournamentNotFound(id))
                }
            val teams = teamRepository.findBySeason(seasonId)
            val included = filterThroughTournament(findCompletedIn(seasonId), through)
            val base =
                assembleBaseRankings(
                    rules = seasonRepository.getRules(seasonId) ?: SeasonRules.defaults(),
                    teams = teams,
                    included = included,
                    allRosters = teamRepository.findRostersBySeason(seasonId),
                    allScores = scoringRepository.getScoresBySeason(seasonId, included.map { it.id }),
                )
            val liveCandidates = liveCandidatesIn(seasonId, today, through)
            Result.Ok(
                base.copy(
                    baseRankings = base.baseRankings.copy(liveEligible = liveCandidates.isNotEmpty()),
                    overlay = overlayIn(seasonId, liveCandidates, live = live),
                ),
            )
        }

    // Rankings and league history both total a season here, so a past season can't drift from its own standings.
    private fun assembleBaseRankings(
        rules: SeasonRules,
        teams: List<Team>,
        included: List<Tournament>,
        allRosters: List<RosterEntry>,
        allScores: List<FantasyScore>,
    ): RankingsPrepared {
        val sideBetPerRound = buildSideBetPerRound(rules, allRosters, allScores, teams.size, rules.sideBetAmount)
        return RankingsPrepared(
            baseRankings = buildBaseRankings(teams, included, allScores, sideBetPerRound),
            overlay = null,
            rankingsContext = RankingsContext(allRosters, rules, sideBetPerRound, numTeams = teams.size),
        )
    }

    /**
     * Holds only finished seasons, since a leader with events still to play is no champion. An unknown league reads
     * as one with no seasons, as the season list does.
     */
    suspend fun getLeagueHistory(leagueId: LeagueId): LeagueHistory =
        tx.read {
            val seasons = seasonRepository.findAll(leagueId = leagueId, seasonYear = null)
            val finished =
                tournamentRepository.findBySeasons(seasons.map { it.id })
                    .filterValues { tournaments -> tournaments.none { it.status in UNFINALIZED } }
            val rules = seasonRepository.getRulesBySeasons(finished.keys)
            val teams = teamRepository.findBySeasons(finished.keys)
            val rosters = teamRepository.findRostersBySeasons(finished.keys)
            val scores =
                scoringRepository.getScoresBySeasons(
                    finished.mapValues { (_, tournaments) -> tournaments.map { it.id } },
                )
            val histories =
                seasons.filter { it.id in finished }.map { season ->
                    val seasonTeams = teams[season.id].orEmpty()
                    val base =
                        assembleBaseRankings(
                            rules = rules[season.id] ?: SeasonRules.defaults(),
                            teams = seasonTeams,
                            included = finished.getValue(season.id),
                            allRosters = rosters[season.id].orEmpty(),
                            allScores = scores[season.id].orEmpty(),
                        )
                    toSeasonHistory(season, seasonTeams, base.baseRankings)
                }
            LeagueHistory(seasons = histories, owners = toOwnerCareers(histories))
        }

    private fun buildBaseRankings(
        teams: List<Team>,
        included: List<Tournament>,
        allScores: List<FantasyScore>,
        sideBetPerRound: List<SideBetRoundSnapshot>,
    ): Rankings {
        val sideBets = aggregateSideBets(sideBetPerRound)
        val sortedIncluded = included.sortedWith(tournamentOrdering)
        val history = buildCumulativeHistory(sortedIncluded, allScores, teams)
        val currentTotals = history.lastOrNull() ?: teams.associate { it.id to BigDecimal.ZERO }
        val baseTeams =
            teams.map { team ->
                val subtotal = currentTotals[team.id] ?: BigDecimal.ZERO
                val teamSideBets = sideBets[team.id] ?: BigDecimal.ZERO
                TeamRanking(
                    teamId = team.id,
                    teamName = team.teamName,
                    subtotal = subtotal,
                    sideBets = teamSideBets,
                    totalCash = subtotal.add(teamSideBets),
                    series =
                        history.map { snapshot ->
                            (snapshot[team.id] ?: BigDecimal.ZERO).add(teamSideBets)
                        },
                )
            }.sortedByDescending { it.totalCash }
        return Rankings(
            teams = baseTeams,
            weeks = sortedIncluded.map { it.week.orEmpty() },
            tournamentNames = sortedIncluded.map { it.name },
        )
    }

    /**
     * Per-golfer rankings across the season — replaces the legacy UI
     * flow that fetched one [getReport] per tournament and aggregated
     * client-side. Loads all the same data that flow needed (rosters,
     * scores, results, golfers) once, walks it in pure code, and
     * returns one response. Live overlay folds ESPN previews in via
     * [LiveOverlayService.overlayPlayerRankings] so non-finalized
     * tournaments contribute projected earnings to the totals.
     */
    suspend fun getPlayerRankings(
        seasonId: SeasonId,
        throughTournamentId: TournamentId? = null,
        live: Boolean = false,
    ): Result<PlayerRankings, ReportError> {
        val today = LocalDate.now(ESPN_SCHEDULE_ZONE)
        val prepared =
            gatherPlayerRankings(seasonId, throughTournamentId, live = live, today = today)
                .getOrElse { return Result.Err(it) }
        val finalAcc =
            prepared.overlay?.let { overlay ->
                liveOverlayService.overlayPlayerRankings(
                    previewCtx = overlay.previewCtx,
                    base = prepared.baseAcc,
                    candidates = overlay.candidates,
                    rules = prepared.rules,
                )
            } ?: prepared.baseAcc
        return Result.Ok(
            composePlayerRankings(
                finalAcc,
                prepared.rosterIndex,
                prepared.golfersById,
                liveEligible = prepared.liveEligible,
            ),
        )
    }

    private suspend fun gatherPlayerRankings(
        seasonId: SeasonId,
        throughTournamentId: TournamentId?,
        live: Boolean,
        today: LocalDate,
    ): Result<PlayerRankingsPrepared, ReportError> =
        tx.read {
            seasonRepository.findById(seasonId)
                ?: return@read Result.Err(ReportError.SeasonNotFound(seasonId))
            val through =
                throughTournamentId?.let { id ->
                    tournamentRepository.findById(id)
                        ?: return@read Result.Err(ReportError.TournamentNotFound(id))
                }
            val rules = seasonRepository.getRules(seasonId) ?: SeasonRules.defaults()
            val teams = teamRepository.findBySeason(seasonId)
            val allGolfers = golferRepository.findAll(search = null)
            val golfersById = allGolfers.associateBy { it.id }
            val included = filterThroughTournament(findCompletedIn(seasonId), through)
            val includedIds = included.map { it.id }
            val allRosters = teamRepository.findRostersBySeason(seasonId)
            val rosteredGolferIds = allRosters.map { it.golferId }.toSet()
            val allScores = scoringRepository.getScoresBySeason(seasonId, includedIds)
            val allResults = tournamentRepository.getResultsByTournaments(includedIds)
            val baseAcc =
                buildPlayerRankingsAcc(
                    allScores = allScores,
                    allResults = allResults,
                    tournamentsById = included.associateBy { it.id },
                    rosteredGolferIds = rosteredGolferIds,
                    golfersById = golfersById,
                    rules = rules,
                )
            val liveCandidates = liveCandidatesIn(seasonId, today, through)
            Result.Ok(
                PlayerRankingsPrepared(
                    baseAcc = baseAcc,
                    liveEligible = liveCandidates.isNotEmpty(),
                    overlay = overlayIn(seasonId, liveCandidates, live = live),
                    rules = rules,
                    rosterIndex = buildRosterIndex(teams, allRosters, golfersById),
                    golfersById = golfersById,
                ),
            )
        }

    context(ctx: TransactionContext)
    private fun findCompletedIn(seasonId: SeasonId): List<Tournament> =
        tournamentRepository.findAll(
            TournamentFilter(seasonId = seasonId, statuses = setOf(TournamentStatus.Completed)),
        )

    // [hasLiveCandidate] reads with this too, so the route's cache bypass applies the overlays' own rule.
    context(ctx: TransactionContext)
    private fun findLiveOverlayCandidatesIn(
        seasonId: SeasonId,
        today: LocalDate,
    ): List<Tournament> =
        tournamentRepository.findAll(
            TournamentFilter(
                seasonId = seasonId,
                statuses = UNFINALIZED,
                startsBefore = liveOverlayWindowEnd(today),
            ),
        )

    /**
     * Every live-overlay candidate strictly before [through], plus [through] itself when it is one, in play order
     * so the overlay folds them as they'd play out. None without a cutoff: the All Tournaments rollups count
     * finalized results alone.
     */
    context(ctx: TransactionContext)
    private fun liveCandidatesIn(
        seasonId: SeasonId,
        today: LocalDate,
        through: Tournament?,
    ): List<Tournament> {
        if (through == null) return emptyList()
        val priorLiveCandidates = findLiveOverlayCandidatesIn(seasonId, today).filter { isBefore(it, through) }
        val selectedIfLive = if (through.isLiveOverlayCandidate(today)) listOf(through) else emptyList()
        return (priorLiveCandidates + selectedIfLive).sortedWith(tournamentOrdering)
    }

    context(ctx: TransactionContext)
    private fun overlayIn(
        seasonId: SeasonId,
        candidates: List<Tournament>,
        live: Boolean,
    ): PreparedOverlay? =
        if (live && candidates.isNotEmpty()) {
            PreparedOverlay(
                candidates = candidates,
                previewCtx = liveOverlayService.loadLivePreviewContextIn(seasonId, candidates),
            )
        } else {
            null
        }

    /**
     * Top-10 finishes for a single golfer over the season — driven from
     * [TournamentResult] (real leaderboard), not [FantasyScore], so the
     * payouts shown represent what one full-ownership team would have
     * earned, independent of which fantasy teams actually rostered them.
     */
    suspend fun getGolferHistory(
        seasonId: SeasonId,
        golferId: GolferId,
    ): Result<GolferHistory, ReportError> =
        tx.read {
            seasonRepository.findById(seasonId)
                ?: return@read Result.Err(ReportError.SeasonNotFound(seasonId))
            val golfer =
                golferRepository.findById(golferId)
                    ?: return@read Result.Err(ReportError.GolferNotFound(golferId))
            val rules = seasonRepository.getRules(seasonId) ?: SeasonRules.defaults()
            val completed = findCompletedIn(seasonId)
            val finishByTournament =
                tournamentRepository
                    .findResultsForGolfer(
                        golferId = golferId,
                        tournamentIds = completed.map { it.id },
                        positionAtMost = TOP_TEN_CUTOFF,
                    )
                    .associateBy { it.tournamentId }
            val entries =
                completed
                    .mapNotNull { tournament ->
                        finishByTournament[tournament.id]?.let { finish ->
                            golferHistoryEntry(tournament, finish, rules)
                        }
                    }
                    .sortedBy { it.position }

            Result.Ok(
                GolferHistory(
                    golferName = "${golfer.firstName} ${golfer.lastName}",
                    totalEarnings = entries.fold(BigDecimal.ZERO) { acc, entry -> acc.add(entry.earnings) },
                    topTens = entries.size,
                    results = entries,
                ),
            )
        }
}

private fun golferHistoryEntry(
    tournament: Tournament,
    finish: GolferFinish,
    rules: SeasonRules,
): GolferHistoryEntry =
    GolferHistoryEntry(
        tournament = tournament.name,
        position = finish.position,
        earnings =
            PayoutTable.tieSplitPayout(
                position = finish.position,
                numTied = finish.numTied,
                multiplier = tournament.payoutMultiplier,
                rules = rules,
                isTeamEvent = tournament.isTeamEvent,
            ),
    )

/**
 * What a public method's `tx.read` gather hands the code after it, which runs with no transaction open. [overlay]
 * is null unless the request was live and had a candidate, so a non-live read never pays for the overlay's context.
 */
private data class ReportPrepared(
    val baseReport: WeeklyReport,
    val tournament: Tournament,
    val rules: SeasonRules,
    val overlay: PreparedOverlay?,
)

/**
 * The overlay's context, read in the same snapshot as the base it folds onto. For a report, [candidates] excludes
 * the selected tournament, which the overlay folds separately.
 */
private data class PreparedOverlay(
    val candidates: List<Tournament>,
    val previewCtx: LivePreviewContext,
)

private data class ScorecardsPrepared(
    val stored: List<RoundScorecard>,
    val tournament: Tournament,
    val previewCtx: LivePreviewContext?,
)

private data class RankingsPrepared(
    val baseRankings: Rankings,
    val overlay: PreparedOverlay?,
    val rankingsContext: RankingsContext,
)

private data class PlayerRankingsPrepared(
    val baseAcc: PlayerRankingsAcc,
    val liveEligible: Boolean,
    val overlay: PreparedOverlay?,
    val rules: SeasonRules,
    val rosterIndex: Map<GolferId, PlayerRosterInfo>,
    val golfersById: Map<GolferId, Golfer>,
)

/**
 * Bag of pre-loaded data the pure [assembleWeeklyReport] needs. Bundled
 * into one type so the assembly signature stays short and so future
 * callers (live overlay, season-aggregate report) can build the same
 * shape without re-deriving the parameter list.
 */
internal data class WeeklyReportInputs(
    val rules: SeasonRules,
    val teams: List<Team>,
    val tournament: Tournament,
    val results: List<TournamentResult>,
    val golfersWithScorecards: Set<GolferId>,
    val allGolfers: List<Golfer>,
    val scores: List<FantasyScore>,
    val throughTournaments: List<Tournament>,
    val allRosters: List<RosterEntry>,
    val throughScores: List<FantasyScore>,
)

/**
 * Bag of pre-loaded data the season-aggregate assembly needs. Different
 * shape from [WeeklyReportInputs] because we don't have a single
 * `tournament` to anchor on — every column rolls across `completed`.
 */
internal data class SeasonReportInputs(
    val rules: SeasonRules,
    val teams: List<Team>,
    val allGolfers: List<Golfer>,
    val completed: List<Tournament>,
    val allRosters: List<RosterEntry>,
    val allScores: List<FantasyScore>,
    val allResults: List<TournamentResult>,
)

// ----- Pure assembly -----

internal fun assembleWeeklyReport(inputs: WeeklyReportInputs): WeeklyReport {
    val derived = deriveReportContext(inputs)
    val teamColumns = inputs.teams.map { team -> buildTeamColumnFromContext(team, inputs, derived) }
    val rosteredGolferIds = inputs.allRosters.map { it.golferId }.toSet()
    val undraftedTopTens =
        buildUndraftedForTournament(
            results = inputs.results,
            rosteredGolferIds = rosteredGolferIds,
            golfersById = derived.golfersById,
            multiplier = inputs.tournament.payoutMultiplier,
            rules = inputs.rules,
            isTeamEvent = inputs.tournament.isTeamEvent,
        )
    val sideBetDetail =
        buildSideBetDetail(derived.sideBetPerRound, inputs.teams, inputs.allRosters, derived.golfersById)
    val leaderboard =
        buildPersistedLeaderboard(
            results = inputs.results,
            golfersWithScorecards = inputs.golfersWithScorecards,
            golfersById = derived.golfersById,
            teamsByGolfer = teamNamesByGolfer(inputs.allRosters, inputs.teams),
        )

    return WeeklyReport(
        scope = ReportScope.Tournament,
        tournament = buildTournamentInfo(inputs.tournament),
        teams = teamColumns,
        undraftedTopTens = undraftedTopTens,
        sideBetRules = inputs.rules.toReportSideBetRules(),
        sideBetDetail = sideBetDetail,
        standingsOrder = buildStandingsOrder(teamColumns),
        liveLeaderboard = leaderboard,
    )
}

private fun teamNamesByGolfer(
    rosters: List<RosterEntry>,
    teams: List<Team>,
): Map<GolferId, List<String>> {
    val nameByTeam = teams.associate { it.id to it.teamName }
    return rosters
        .groupBy { it.golferId }
        .mapValues { (_, entries) -> entries.mapNotNull { nameByTeam[it.teamId] } }
}

internal fun buildPersistedLeaderboard(
    results: List<TournamentResult>,
    golfersWithScorecards: Set<GolferId>,
    golfersById: Map<GolferId, Golfer>,
    teamsByGolfer: Map<GolferId, List<String>>,
): List<LiveLeaderboardEntry> =
    results
        .filter { it.position != null }
        .sortedBy { it.position }
        .inCompetitorSlots(TournamentResult::pairKey)
        .map { slot ->
            val lead = slot.lead
            LiveLeaderboardEntry(
                position = lead.position,
                scoreToPar = lead.scoreToPar,
                players =
                    slot.members.map { result ->
                        LeaderboardPlayer(
                            name = golfersById[result.golferId]?.let { "${it.firstName} ${it.lastName}" } ?: "?",
                            teamNames = teamsByGolfer[result.golferId].orEmpty(),
                        )
                    },
                roundScores = listOfNotNull(lead.round1, lead.round2, lead.round3, lead.round4),
                totalStrokes = lead.totalStrokes,
                scorecardKey = lead.golferId.takeIf { it in golfersWithScorecards }?.let(::ScorecardKey),
            )
        }

/**
 * Pre-derived lookups + per-team aggregates the team-column builder
 * needs. Computed once per report so each column build is O(1) lookups
 * against shared maps rather than O(N) walks of the loaded data.
 */
private data class ReportContext(
    val golfersById: Map<GolferId, Golfer>,
    val resultsByGolfer: Map<GolferId, TournamentResult>,
    val scoresByTeamGolfer: Map<Pair<TeamId, GolferId>, FantasyScore>,
    val cumulativeByTeamGolfer: Map<Pair<TeamId, GolferId>, Pair<BigDecimal, Int>>,
    val priorWeeklyByTeam: Map<TeamId, BigDecimal>,
    val cumulativeTopTenCounts: Map<TeamId, Int>,
    val cumulativeTopTenEarnings: Map<TeamId, BigDecimal>,
    val sideBetPerRound: List<SideBetRoundSnapshot>,
    val sideBetResults: Map<TeamId, BigDecimal>,
    val finishByPosition: Map<Int, ReportCellFinish>,
)

private fun deriveReportContext(inputs: WeeklyReportInputs): ReportContext {
    val numTeams = inputs.teams.size
    val sideBetPerRound =
        buildSideBetPerRound(
            inputs.rules,
            inputs.allRosters,
            inputs.throughScores,
            numTeams,
            inputs.rules.sideBetAmount,
        )
    return ReportContext(
        golfersById = inputs.allGolfers.associateBy { it.id },
        resultsByGolfer = inputs.results.associateBy { it.golferId },
        scoresByTeamGolfer = inputs.scores.associateBy { it.teamId to it.golferId },
        cumulativeByTeamGolfer =
            inputs.throughScores.groupBy { it.teamId to it.golferId }
                .mapValues { (_, scores) -> scores.sumPoints() to scores.size },
        priorWeeklyByTeam =
            buildPriorWeekly(
                inputs.throughTournaments,
                inputs.throughScores,
                inputs.tournament,
                inputs.teams,
                numTeams,
            ),
        cumulativeTopTenCounts =
            inputs.throughScores.groupBy { it.teamId }.mapValues { (_, scores) -> scores.size },
        cumulativeTopTenEarnings =
            inputs.throughScores.groupBy { it.teamId }.mapValues { (_, scores) -> scores.sumPoints() },
        sideBetPerRound = sideBetPerRound,
        sideBetResults = aggregateSideBets(sideBetPerRound),
        finishByPosition =
            inputs.results.mapNotNull { it.position }.groupingBy { it }.eachCount()
                .mapValues { (position, numTied) ->
                    finishAt(position = position, numTied = numTied, isTeamEvent = inputs.tournament.isTeamEvent)
                },
    )
}

private fun buildTeamColumnFromContext(
    team: Team,
    inputs: WeeklyReportInputs,
    ctx: ReportContext,
): ReportTeamColumn =
    buildReportTeamColumn(
        team = team,
        allRosters = inputs.allRosters,
        golfersById = ctx.golfersById,
        resultsByGolfer = ctx.resultsByGolfer,
        scoresByTeamGolfer = ctx.scoresByTeamGolfer,
        tournamentScores = inputs.scores,
        cumulativeByTeamGolfer = ctx.cumulativeByTeamGolfer,
        priorWeeklyByTeam = ctx.priorWeeklyByTeam,
        cumulativeTopTenCounts = ctx.cumulativeTopTenCounts,
        cumulativeTopTenEarnings = ctx.cumulativeTopTenEarnings,
        sideBetResults = ctx.sideBetResults,
        finishByPosition = ctx.finishByPosition,
        numTeams = inputs.teams.size,
    )

internal fun buildTournamentInfo(tournament: Tournament): ReportTournamentInfo =
    ReportTournamentInfo(
        name = tournament.name,
        startDate = tournament.startDate.toString(),
        endDate = tournament.endDate.toString(),
        status = tournament.status,
        payoutMultiplier = tournament.payoutMultiplier,
        week = tournament.week,
    )

/**
 * The season-aggregate report has no tournament: a static name, baseline multiplier, the rest null.
 * [ReportScope.Season] marks the season view — a null here must not be read as that signal.
 */
private fun seasonTournamentInfo(): ReportTournamentInfo =
    ReportTournamentInfo(
        name = "All Tournaments",
        startDate = null,
        endDate = null,
        status = null,
        payoutMultiplier = BigDecimal.ONE,
        week = null,
    )

/**
 * Pure: assemble the season-aggregate report. Each team column shows
 * cumulative season earnings (`weeklyTotal` is the season total for
 * the column; `previous` is zero because there's nothing prior to
 * "all of it"). Cells use [buildSeasonCells] which renders top-ten
 * counts ("3x") in place of a position string.
 */
internal fun assembleSeasonReport(inputs: SeasonReportInputs): WeeklyReport {
    val golfersById = inputs.allGolfers.associateBy { it.id }
    val numTeams = inputs.teams.size
    val cumulativeByTeamGolfer =
        inputs.allScores.groupBy { it.teamId to it.golferId }
            .mapValues { (_, scores) -> scores.sumPoints() to scores.size }
    val topTensByTeam = inputs.allScores.groupBy { it.teamId }.mapValues { (_, scores) -> scores.sumPoints() }
    val topTenCountByTeam = inputs.allScores.groupBy { it.teamId }.mapValues { (_, scores) -> scores.size }
    val totalPot = topTensByTeam.values.fold(BigDecimal.ZERO, BigDecimal::add)

    val sideBetPerRound =
        buildSideBetPerRound(inputs.rules, inputs.allRosters, inputs.allScores, numTeams, inputs.rules.sideBetAmount)
    val sideBetResults = aggregateSideBets(sideBetPerRound)

    val teamColumns =
        inputs.teams.map { team ->
            val roster =
                inputs.allRosters.filter { it.teamId == team.id }.sortedBy { it.draftRound ?: Int.MAX_VALUE }
            val cells = buildSeasonCells(roster, golfersById, cumulativeByTeamGolfer, team.id)
            val teamTopTenEarnings = topTensByTeam[team.id] ?: BigDecimal.ZERO
            val weeklyTotal = teamTopTenEarnings.multiply(BigDecimal(numTeams)).subtract(totalPot)
            val sideBetTotal = sideBetResults[team.id] ?: BigDecimal.ZERO
            ReportTeamColumn(
                teamId = team.id,
                teamName = team.teamName,
                cells = cells,
                topTenEarnings = teamTopTenEarnings,
                weeklyTotal = weeklyTotal,
                previous = BigDecimal.ZERO,
                subtotal = weeklyTotal,
                topTenCount = topTenCountByTeam[team.id] ?: 0,
                topTenMoney = teamTopTenEarnings,
                sideBets = sideBetTotal,
                totalCash = weeklyTotal.add(sideBetTotal),
            )
        }

    val rosteredGolferIds = inputs.allRosters.map { it.golferId }.toSet()
    val undraftedAgg =
        buildUndraftedAgg(inputs.allResults, inputs.completed, rosteredGolferIds, golfersById, inputs.rules)
    val sideBetDetail = buildSideBetDetail(sideBetPerRound, inputs.teams, inputs.allRosters, golfersById)

    return WeeklyReport(
        scope = ReportScope.Season,
        tournament = seasonTournamentInfo(),
        teams = teamColumns,
        undraftedTopTens = undraftedAgg,
        sideBetRules = inputs.rules.toReportSideBetRules(),
        sideBetDetail = sideBetDetail,
        standingsOrder = buildStandingsOrder(teamColumns),
    )
}

private fun buildSeasonCells(
    roster: List<RosterEntry>,
    golfersById: Map<GolferId, Golfer>,
    cumulative: Map<Pair<TeamId, GolferId>, Pair<BigDecimal, Int>>,
    teamId: TeamId,
): List<ReportCell> =
    (1..ROUNDS_PER_REPORT).map { round ->
        val entry = roster.firstOrNull { it.draftRound == round } ?: return@map emptyCell(round)
        val (earnings, topTens) = cumulative[teamId to entry.golferId] ?: (BigDecimal.ZERO to 0)
        val golferName = golfersById[entry.golferId]?.lastName?.uppercase() ?: "?"
        val positionLabel = if (topTens > 0) "${topTens}x" else null
        ReportCell(
            round = round,
            golferName = golferName,
            golferId = entry.golferId,
            positionLabel = positionLabel,
            finish = null,
            earnings = earnings,
            ownershipPct = entry.ownershipPct,
            seasonEarnings = earnings,
            seasonTopTens = topTens,
            inField = false,
        )
    }

/**
 * Aggregate undrafted top-10 finishes across the season. One row per
 * golfer regardless of how many tournaments they finished top-10 in;
 * `payout` sums every qualifying finish's tieSplitPayout. Sorted by
 * total payout descending so the most-missed names surface first.
 */
internal fun buildUndraftedAgg(
    allResults: List<TournamentResult>,
    completed: List<Tournament>,
    rosteredGolferIds: Set<GolferId>,
    golfersById: Map<GolferId, Golfer>,
    rules: SeasonRules,
): List<UndraftedGolfer> {
    val resultsByTournament = allResults.groupBy { it.tournamentId }
    val tournamentById = completed.associateBy { it.id }
    return allResults
        .filter { result ->
            val position = result.position ?: return@filter false
            position <= TOP_TEN_CUTOFF && result.golferId !in rosteredGolferIds
        }
        .groupBy { it.golferId }
        .map { (golferId, results) ->
            val golfer = golfersById[golferId]
            val name = golfer?.let { "${it.firstName.firstOrNull() ?: '?'}. ${it.lastName}" } ?: "?"
            val totalPayout =
                results.fold(BigDecimal.ZERO) { acc, result ->
                    val tournament = tournamentById[result.tournamentId]
                    val multiplier = tournament?.payoutMultiplier ?: BigDecimal.ONE
                    val isTeamEvent = tournament?.isTeamEvent ?: false
                    val tournamentResults = resultsByTournament[result.tournamentId].orEmpty()
                    val numTied = tournamentResults.count { it.position == result.position }
                    acc.add(
                        PayoutTable.tieSplitPayout(
                            position = result.position ?: NEVER_PAID_POSITION,
                            numTied = numTied,
                            multiplier = multiplier,
                            rules = rules,
                            isTeamEvent = isTeamEvent,
                        ),
                    )
                }
            UndraftedGolfer(name = name, payout = totalPayout)
        }
        .sortedByDescending { it.payout }
}

/**
 * Cumulative-by-tournament running total per team, returned as one
 * snapshot map per included tournament in chronological order. Used by
 * [getRankings] to render the line-chart series. Each snapshot is the
 * sum of all weekly +/- through that tournament inclusive.
 */
internal fun buildCumulativeHistory(
    sortedTournaments: List<Tournament>,
    allScores: List<FantasyScore>,
    teams: List<Team>,
): List<Map<TeamId, BigDecimal>> {
    val numTeams = teams.size
    val initial = teams.associate { it.id to BigDecimal.ZERO }
    return sortedTournaments
        .runningFold(initial) { cumulative, tournament ->
            val tournamentScores = allScores.filter { it.tournamentId == tournament.id }
            val teamTopTens =
                tournamentScores.groupBy { it.teamId }.mapValues { (_, scores) -> scores.sumPoints() }
            val totalPot = teamTopTens.values.fold(BigDecimal.ZERO, BigDecimal::add)
            teams.associate { team ->
                val weeklyTotal =
                    (teamTopTens[team.id] ?: BigDecimal.ZERO).multiply(BigDecimal(numTeams)).subtract(totalPot)
                team.id to (cumulative[team.id] ?: BigDecimal.ZERO).add(weeklyTotal)
            }
        }
        .drop(1)
}

/**
 * Sum the per-team weekly +/- across every prior tournament in
 * chronological order. Each prior tournament is itself zero-sum across
 * teams: a team's weekly = (its top-10 earnings × N) − (sum of all
 * top-10 earnings). Used as the `previous` running total in the report.
 */
internal fun buildPriorWeekly(
    throughTournaments: List<Tournament>,
    throughScores: List<FantasyScore>,
    tournament: Tournament,
    teams: List<Team>,
    numTeams: Int,
): Map<TeamId, BigDecimal> {
    val priorTournaments = throughTournaments.filter { isBefore(it, tournament) }
    val priorTournamentIds = priorTournaments.map { it.id }.toSet()
    val priorScoresByTournament =
        throughScores
            .filter { it.tournamentId in priorTournamentIds }
            .groupBy { it.tournamentId }
    val perTournamentDeltas =
        priorScoresByTournament.values.flatMap { tournamentScores ->
            val teamTopTens =
                tournamentScores.groupBy { it.teamId }.mapValues { (_, scores) -> scores.sumPoints() }
            val totalPot = teamTopTens.values.fold(BigDecimal.ZERO, BigDecimal::add)
            teams.map { team ->
                val earned = teamTopTens[team.id] ?: BigDecimal.ZERO
                team.id to earned.multiply(BigDecimal(numTeams)).subtract(totalPot)
            }
        }
    return perTournamentDeltas
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, deltas) -> deltas.fold(BigDecimal.ZERO, BigDecimal::add) }
}

@Suppress("LongParameterList")
internal fun buildReportTeamColumn(
    team: Team,
    allRosters: List<RosterEntry>,
    golfersById: Map<GolferId, Golfer>,
    resultsByGolfer: Map<GolferId, TournamentResult>,
    scoresByTeamGolfer: Map<Pair<TeamId, GolferId>, FantasyScore>,
    tournamentScores: List<FantasyScore>,
    cumulativeByTeamGolfer: Map<Pair<TeamId, GolferId>, Pair<BigDecimal, Int>>,
    priorWeeklyByTeam: Map<TeamId, BigDecimal>,
    cumulativeTopTenCounts: Map<TeamId, Int>,
    cumulativeTopTenEarnings: Map<TeamId, BigDecimal>,
    sideBetResults: Map<TeamId, BigDecimal>,
    finishByPosition: Map<Int, ReportCellFinish>,
    numTeams: Int,
): ReportTeamColumn {
    val roster =
        allRosters
            .filter { it.teamId == team.id }
            .sortedBy { it.draftRound ?: Int.MAX_VALUE }
    val cells =
        buildWeeklyCells(
            roster = roster,
            golfersById = golfersById,
            resultsByGolfer = resultsByGolfer,
            scoresByTeamGolfer = scoresByTeamGolfer,
            cumulativeByTeamGolfer = cumulativeByTeamGolfer,
            finishByPosition = finishByPosition,
            teamId = team.id,
        )

    val weeklyTopTenEarnings = cells.fold(BigDecimal.ZERO) { acc, cell -> acc.add(cell.earnings) }
    val totalPot =
        tournamentScores.groupBy { it.teamId }
            .values
            .fold(BigDecimal.ZERO) { acc, group -> acc.add(group.sumPoints()) }
    val weeklyTotal = weeklyTopTenEarnings.multiply(BigDecimal(numTeams)).subtract(totalPot)
    val previous = priorWeeklyByTeam[team.id] ?: BigDecimal.ZERO
    val subtotal = previous.add(weeklyTotal)
    val sideBetTotal = sideBetResults[team.id] ?: BigDecimal.ZERO

    return ReportTeamColumn(
        teamId = team.id,
        teamName = team.teamName,
        cells = cells,
        topTenEarnings = weeklyTopTenEarnings,
        weeklyTotal = weeklyTotal,
        previous = previous,
        subtotal = subtotal,
        topTenCount = cumulativeTopTenCounts[team.id] ?: 0,
        topTenMoney = cumulativeTopTenEarnings[team.id] ?: BigDecimal.ZERO,
        sideBets = sideBetTotal,
        totalCash = subtotal.add(sideBetTotal),
    )
}

private fun buildWeeklyCells(
    roster: List<RosterEntry>,
    golfersById: Map<GolferId, Golfer>,
    resultsByGolfer: Map<GolferId, TournamentResult>,
    scoresByTeamGolfer: Map<Pair<TeamId, GolferId>, FantasyScore>,
    cumulativeByTeamGolfer: Map<Pair<TeamId, GolferId>, Pair<BigDecimal, Int>>,
    finishByPosition: Map<Int, ReportCellFinish>,
    teamId: TeamId,
): List<ReportCell> =
    (1..ROUNDS_PER_REPORT).map { round ->
        val entry = roster.firstOrNull { it.draftRound == round }
        if (entry == null) {
            emptyCell(round)
        } else {
            cellForEntry(
                round = round,
                entry = entry,
                teamId = teamId,
                golfersById = golfersById,
                resultsByGolfer = resultsByGolfer,
                scoresByTeamGolfer = scoresByTeamGolfer,
                cumulativeByTeamGolfer = cumulativeByTeamGolfer,
                finishByPosition = finishByPosition,
            )
        }
    }

private fun cellForEntry(
    round: Int,
    entry: RosterEntry,
    teamId: TeamId,
    golfersById: Map<GolferId, Golfer>,
    resultsByGolfer: Map<GolferId, TournamentResult>,
    scoresByTeamGolfer: Map<Pair<TeamId, GolferId>, FantasyScore>,
    cumulativeByTeamGolfer: Map<Pair<TeamId, GolferId>, Pair<BigDecimal, Int>>,
    finishByPosition: Map<Int, ReportCellFinish>,
): ReportCell {
    val golferName = golfersById[entry.golferId]?.lastName?.uppercase() ?: "?"
    val result = resultsByGolfer[entry.golferId]
    val score = scoresByTeamGolfer[teamId to entry.golferId]
    val finish = result?.position?.let { finishByPosition[it] }
    val (cumulativeEarnings, cumulativeTopTens) =
        cumulativeByTeamGolfer[teamId to entry.golferId] ?: (BigDecimal.ZERO to 0)
    return ReportCell(
        round = round,
        golferName = golferName,
        golferId = entry.golferId,
        positionLabel = finish?.label(),
        finish = finish,
        earnings = score?.points ?: BigDecimal.ZERO,
        ownershipPct = entry.ownershipPct,
        seasonEarnings = cumulativeEarnings,
        seasonTopTens = cumulativeTopTens,
        inField = false,
    )
}

private fun emptyCell(round: Int): ReportCell =
    ReportCell(
        round = round,
        golferName = null,
        golferId = null,
        positionLabel = null,
        finish = null,
        earnings = BigDecimal.ZERO,
        ownershipPct = BigDecimal(100),
        seasonEarnings = BigDecimal.ZERO,
        seasonTopTens = 0,
        inField = false,
    )

internal fun buildUndraftedForTournament(
    results: List<TournamentResult>,
    rosteredGolferIds: Set<GolferId>,
    golfersById: Map<GolferId, Golfer>,
    multiplier: BigDecimal,
    rules: SeasonRules,
    isTeamEvent: Boolean,
): List<UndraftedGolfer> =
    results
        .filter { result ->
            val position = result.position ?: return@filter false
            position <= TOP_TEN_CUTOFF && result.golferId !in rosteredGolferIds
        }
        .sortedBy { it.position ?: Int.MAX_VALUE }
        .map { result ->
            val golfer = golfersById[result.golferId]
            val name = golfer?.let { "${it.firstName.firstOrNull() ?: '?'}. ${it.lastName}" } ?: "?"
            val numTied = results.count { it.position == result.position }
            val payout =
                PayoutTable.tieSplitPayout(
                    position = result.position ?: NEVER_PAID_POSITION,
                    numTied = numTied,
                    multiplier = multiplier,
                    rules = rules,
                    isTeamEvent = isTeamEvent,
                )
            UndraftedGolfer(name = name, payout = payout)
        }

/**
 * Snapshot of one side-bet round: the per-team cumulative earnings the
 * winners are picked from, and the per-team payouts for that round.
 * Carries the round number so [buildSideBetDetail] can emit the rounds in
 * the same order [SeasonRules.sideBetRounds] declares them.
 */
internal data class SideBetRoundSnapshot(
    val round: Int,
    val teamCumulativeEarnings: Map<TeamId, BigDecimal>,
    val payouts: Map<TeamId, BigDecimal>,
)

/** Empty when side bets are off, which a season says with no rounds or a zero amount alike. */
internal fun SeasonRules.stakedSideBetRounds(): List<Int> =
    if (sideBetAmount.signum() == 0) emptyList() else sideBetRounds

internal fun SeasonRules.toReportSideBetRules(): ReportSideBetRules? =
    stakedSideBetRounds().takeIf { it.isNotEmpty() }?.let { rounds ->
        ReportSideBetRules(amountPerTeam = sideBetAmount, rounds = rounds)
    }

internal fun buildSideBetPerRound(
    rules: SeasonRules,
    allRosters: List<RosterEntry>,
    allScores: List<FantasyScore>,
    numTeams: Int,
    sideBetPerTeam: BigDecimal,
): List<SideBetRoundSnapshot> =
    rules.stakedSideBetRounds().map { round ->
        val roundPicks = allRosters.filter { it.draftRound == round }
        val teamTotals =
            roundPicks.associate { entry ->
                val total =
                    allScores
                        .filter { it.teamId == entry.teamId && it.golferId == entry.golferId }
                        .sumPoints()
                entry.teamId to total
            }
        val payouts = pickSideBetPayouts(teamTotals, numTeams, sideBetPerTeam)
        SideBetRoundSnapshot(round = round, teamCumulativeEarnings = teamTotals, payouts = payouts)
    }

internal fun aggregateSideBets(perRound: List<SideBetRoundSnapshot>): Map<TeamId, BigDecimal> =
    perRound
        .flatMap { snapshot -> snapshot.payouts.entries.map { it.key to it.value } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, amounts) -> amounts.fold(BigDecimal.ZERO, BigDecimal::add) }

internal fun buildSideBetDetail(
    perRound: List<SideBetRoundSnapshot>,
    teams: List<Team>,
    allRosters: List<RosterEntry>,
    golfersById: Map<GolferId, Golfer>,
): List<ReportSideBetRound> =
    perRound.map { snapshot ->
        val outcomes = settleSideBetOutcomes(snapshot.teamCumulativeEarnings)
        val teamEntries =
            teams.map { team ->
                val entry = allRosters.firstOrNull { it.teamId == team.id && it.draftRound == snapshot.round }
                val golferName = entry?.let { golfersById[it.golferId]?.lastName?.uppercase() } ?: "—"
                ReportSideBetTeamEntry(
                    teamId = team.id,
                    teamName = team.teamName,
                    golferName = golferName,
                    cumulativeEarnings = snapshot.teamCumulativeEarnings[team.id] ?: BigDecimal.ZERO,
                    payout = snapshot.payouts[team.id] ?: BigDecimal.ZERO,
                    outcome = outcomes[team.id],
                )
            }
        ReportSideBetRound(round = snapshot.round, teams = teamEntries.rankedByCumulative(teams.map(Team::id)))
    }

private fun List<FantasyScore>.sumPoints(): BigDecimal = fold(BigDecimal.ZERO) { acc, score -> acc.add(score.points) }

private const val ROUNDS_PER_REPORT = 8
private const val TOP_TEN_CUTOFF = 10

private val UNFINALIZED: Set<TournamentStatus> = setOf(TournamentStatus.Upcoming, TournamentStatus.InProgress)

// Sentinel position fed to [PayoutTable.tieSplitPayout] when the result has no position —
// past the payout zone so the table returns 0.
private const val NEVER_PAID_POSITION = 99

// ----- Player rankings assembly -----

/**
 * Per-golfer roster context used to populate `teamName` / `draftRound`
 * on drafted [PlayerRankingsRow] entries. If a golfer is rostered by
 * multiple teams (rare but legal — drafted across multiple fantasy
 * teams), the LAST team encountered wins. Order is whatever the
 * caller produces; in practice [WeeklyReportService.getPlayerRankings]
 * passes them in `teamRepository.findRostersBySeason` order —
 * `(team_id, draft_round, acquired_at)` — which is stable across requests.
 */
internal data class PlayerRosterInfo(
    val teamName: String,
    val draftRound: Int,
    val fullName: String,
)

internal fun buildRosterIndex(
    teams: List<Team>,
    allRosters: List<RosterEntry>,
    golfersById: Map<GolferId, Golfer>,
): Map<GolferId, PlayerRosterInfo> {
    val teamNameById = teams.associate { it.id to it.teamName }
    return allRosters
        .mapNotNull { entry -> rosterIndexEntry(entry, teamNameById, golfersById) }
        .toMap()
}

private fun rosterIndexEntry(
    entry: RosterEntry,
    teamNameById: Map<TeamId, String>,
    golfersById: Map<GolferId, Golfer>,
): Pair<GolferId, PlayerRosterInfo>? {
    val teamName = teamNameById[entry.teamId] ?: return null
    val golfer = golfersById[entry.golferId] ?: return null
    val draftRound = entry.draftRound ?: return null
    return entry.golferId to
        PlayerRosterInfo(
            teamName = teamName,
            draftRound = draftRound,
            fullName = "${golfer.firstName} ${golfer.lastName}",
        )
}

/**
 * Drafted rows sum ownership-adjusted [FantasyScore] points, one per (team, finish), so N co-owners
 * make N top tens. Undrafted rows are top-10 [TournamentResult]s nobody rostered, paid by the same
 * [PayoutTable.tieSplitPayout] helper [buildUndraftedAgg] uses, keyed per [PlayerRankingsAcc.undrafted].
 */
internal fun buildPlayerRankingsAcc(
    allScores: List<FantasyScore>,
    allResults: List<TournamentResult>,
    tournamentsById: Map<TournamentId, Tournament>,
    rosteredGolferIds: Set<GolferId>,
    golfersById: Map<GolferId, Golfer>,
    rules: SeasonRules,
): PlayerRankingsAcc {
    val drafted = mutableMapOf<GolferId, DraftedAgg>()
    for (score in allScores) {
        val existing = drafted[score.golferId] ?: DraftedAgg(topTens = 0, totalEarnings = BigDecimal.ZERO)
        drafted[score.golferId] =
            existing.copy(
                topTens = existing.topTens + 1,
                totalEarnings = existing.totalEarnings.add(score.points),
            )
    }

    val resultsByTournament = allResults.groupBy { it.tournamentId }
    val undrafted = mutableMapOf<String, UndraftedAgg>()
    allResults.forEach { result ->
        undraftedRowFromResult(result, tournamentsById, rosteredGolferIds, golfersById, resultsByTournament, rules)
            ?.let { (name, payout) ->
                val existing = undrafted[name] ?: UndraftedAgg(topTens = 0, totalEarnings = BigDecimal.ZERO)
                undrafted[name] =
                    existing.copy(
                        topTens = existing.topTens + 1,
                        totalEarnings = existing.totalEarnings.add(payout),
                        golferIds = existing.golferIds + result.golferId,
                    )
            }
    }

    return PlayerRankingsAcc(
        drafted = drafted.toMap(),
        undrafted = undrafted.toMap(),
        eventsPlayed =
            allResults
                .groupBy(TournamentResult::golferId) { it.tournamentId }
                .mapValues { (_, tournamentIds) -> tournamentIds.distinct().size },
    )
}

/**
 * Compute the (display name, payout) pair contributed by one
 * [TournamentResult], or null when it doesn't qualify (no position,
 * outside the top-10, rostered, or missing the lookup data). Pulled
 * out of [buildPlayerRankingsAcc] so the loop body is a one-liner and
 * detekt sees a single early-exit per branch instead of a stack of
 * `continue`s.
 */
private fun undraftedRowFromResult(
    result: TournamentResult,
    tournamentsById: Map<TournamentId, Tournament>,
    rosteredGolferIds: Set<GolferId>,
    golfersById: Map<GolferId, Golfer>,
    resultsByTournament: Map<TournamentId, List<TournamentResult>>,
    rules: SeasonRules,
): Pair<String, BigDecimal>? {
    val position = result.position ?: return null
    if (position > TOP_TEN_CUTOFF) return null
    if (result.golferId in rosteredGolferIds) return null
    val tournament = tournamentsById[result.tournamentId] ?: return null
    val golfer = golfersById[result.golferId] ?: return null
    val numTied = resultsByTournament[result.tournamentId].orEmpty().count { it.position == position }
    val payout =
        PayoutTable.tieSplitPayout(
            position = position,
            numTied = numTied,
            multiplier = tournament.payoutMultiplier,
            rules = rules,
            isTeamEvent = tournament.isTeamEvent,
        )
    val name = "${golfer.firstName.firstOrNull() ?: '?'}. ${golfer.lastName}"
    return name to payout
}

internal fun composePlayerRankings(
    acc: PlayerRankingsAcc,
    rosterIndex: Map<GolferId, PlayerRosterInfo>,
    golfersById: Map<GolferId, Golfer>,
    liveEligible: Boolean,
): PlayerRankings {
    val draftedRows =
        acc.drafted.entries.map { (golferId, agg) ->
            val roster = rosterIndex[golferId]
            val golfer = golfersById[golferId]
            PlayerRankingsRow(
                key = "g:${golferId.value}",
                golferId = golferId,
                name = roster?.fullName ?: golfer?.let { "${it.firstName} ${it.lastName}" } ?: "?",
                topTens = agg.topTens,
                eventsPlayed = acc.eventsPlayed[golferId] ?: 0,
                totalEarnings = agg.totalEarnings,
                teamName = roster?.teamName,
                draftRound = roster?.draftRound,
            )
        }
    val undraftedRows =
        acc.undrafted.entries.map { (name, agg) ->
            PlayerRankingsRow(
                key = "u:$name",
                golferId = null,
                name = name,
                topTens = agg.topTens,
                eventsPlayed = agg.golferIds.sumOf { acc.eventsPlayed[it] ?: 0 } + agg.unlinkedEvents,
                totalEarnings = agg.totalEarnings,
            )
        }
    val sorted =
        (draftedRows + undraftedRows).sortedWith(
            compareByDescending<PlayerRankingsRow> { it.totalEarnings }
                .thenByDescending { it.topTens }
                .thenBy { it.name },
        )
    return PlayerRankings(players = sorted, live = acc.live, liveEligible = liveEligible)
}
