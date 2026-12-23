package com.cwfgw.tournaments

import com.cwfgw.db.TransactionContext
import com.cwfgw.db.Transactor
import com.cwfgw.db.WriteTransactionContext
import com.cwfgw.espn.EspnImportWarnings
import com.cwfgw.espn.EspnService
import com.cwfgw.espn.EspnTournament
import com.cwfgw.espn.EventImport
import com.cwfgw.espn.findLinkedEvent
import com.cwfgw.result.Result
import com.cwfgw.result.getOrElse
import com.cwfgw.scoring.ScoringError
import com.cwfgw.scoring.ScoringRepository
import com.cwfgw.scoring.ScoringService
import com.cwfgw.scoring.WeeklyScoreResult
import com.cwfgw.seasons.SeasonId
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.LocalDate

private val log = KotlinLogging.logger {}

/**
 * Finalize fetches from ESPN before opening its `tx.update`, so no connection is held across the HTTP round trip.
 */
class TournamentOpsService(
    private val tournamentRepository: TournamentRepository,
    private val scoringService: ScoringService,
    private val scoringRepository: ScoringRepository,
    private val espnService: EspnService,
    private val tx: Transactor,
) {
    suspend fun finalizeAndReport(tournamentId: TournamentId): Result<FinalizedTournament, TournamentOpsError> =
        fetchAndFinalize(tournamentId) { _, _ -> true }

    /** Checked under the lock, since a reset that turns auto-finalize off can commit after the read that asked. */
    suspend fun autoFinalize(tournamentId: TournamentId): Result<FinalizedTournament, TournamentOpsError> =
        fetchAndFinalize(tournamentId) { locked, events ->
            locked.isAutoFinalized && findLinkedEvent(events, locked)?.completed == true
        }

    private suspend fun fetchAndFinalize(
        tournamentId: TournamentId,
        isAllowed: (Tournament, List<EspnTournament>) -> Boolean,
    ): Result<FinalizedTournament, TournamentOpsError> {
        val tournament =
            tx.read { tournamentRepository.findById(tournamentId) }
                ?: return Result.Err(TournamentOpsError.TournamentNotFound(tournamentId))

        val events =
            espnService.fetchEspnEvents(tournament.startDate)
                .getOrElse { return Result.Err(TournamentOpsError.UpstreamUnavailable(it.failure)) }

        return try {
            tx.update { finalizeLockedIn(tournamentId, fetchedFor = tournament.startDate, events, isAllowed) }
        } catch (aborted: FinalizeAborted) {
            log.warn(aborted) { "Finalize of '${tournament.name}' rolled back: ${aborted.error}" }
            Result.Err(aborted.error)
        }
    }

    /**
     * The row may have changed or gone during the ESPN fetch, so the gates read it again under the lock. The linked
     * event is picked by the locked row's ESPN id, so only the fetch's date needs re-checking.
     */
    context(ctx: WriteTransactionContext)
    private fun finalizeLockedIn(
        tournamentId: TournamentId,
        fetchedFor: LocalDate,
        events: List<EspnTournament>,
        isAllowed: (Tournament, List<EspnTournament>) -> Boolean,
    ): Result<FinalizedTournament, TournamentOpsError> {
        val tournament =
            tournamentRepository.findByIdForUpdate(tournamentId)
                ?: return Result.Err(TournamentOpsError.TournamentNotFound(tournamentId))

        if (tournament.status == TournamentStatus.Completed) {
            return Result.Err(TournamentOpsError.TournamentFinalized(tournamentId))
        }

        if (tournament.startDate != fetchedFor) {
            return Result.Err(TournamentOpsError.StartDateChanged(fetchedFor, tournament.startDate))
        }

        if (!isAllowed(tournament, events)) {
            return Result.Err(TournamentOpsError.NotAutoFinalizable(tournamentId))
        }

        val blocking = tournamentRepository.findEarlierUnfinalized(tournament)
        if (blocking.isNotEmpty()) {
            return Result.Err(TournamentOpsError.OutOfOrder(TournamentOpsError.Action.Finalize, blocking))
        }

        log.info { "Finalizing tournament '${tournament.name}' (${tournament.id.value})..." }
        val imported = persistEspnEventsIn(tournament, events)
        imported.warnings.forEach { tournamentRepository.storeImportWarnings(it) }
        // The import completes each match, which its own finalize then refuses: a match not scored here stays
        // unscored until a reset.
        (imported.matches + tournament).forEach { scoreIn(it) }
        log.info { "Finalized '${tournament.name}'" }
        return Result.Ok(
            FinalizedTournament(
                tournament = tournamentRepository.findById(tournamentId) ?: tournament,
                importWarnings = imported.warnings,
            ),
        )
    }

    /** Takes no season or tournament lock: finalize already holds each one it scores, in season → tournament order. */
    context(ctx: WriteTransactionContext)
    private fun scoreIn(tournament: Tournament): WeeklyScoreResult =
        scoringService.calculateScoresIn(tournament.seasonId, tournament.id)
            .getOrElse { throw FinalizeAborted(it.toOpsError(tournament)) }

    suspend fun resetTournament(
        tournamentId: TournamentId,
        autoFinalize: Boolean = true,
    ): Result<Tournament, TournamentOpsError> =
        tx.update {
            // Finalize locks before its upserts; this must match: the reverse order deadlocks the two.
            val tournament =
                tournamentRepository.findByIdForUpdate(tournamentId)
                    ?: return@update Result.Err(TournamentOpsError.TournamentNotFound(tournamentId))

            val blocking = tournamentRepository.findLaterCompleted(tournament)
            if (blocking.isNotEmpty()) {
                return@update Result.Err(TournamentOpsError.OutOfOrder(TournamentOpsError.Action.Reset, blocking))
            }

            log.info { "Resetting tournament '${tournament.name}' (${tournament.id.value})..." }
            scoringRepository.deleteByTournament(tournamentId)
            tournamentRepository.deleteResultsByTournament(tournamentId)
            val updated = tournamentRepository.reset(tournamentId, autoFinalize = autoFinalize)
            log.info { "Reset complete for '${tournament.name}'" }
            Result.Ok(updated ?: tournament)
        }

    /**
     * Reset refuses a tournament with any completed one after it, so it accepts exactly the completed ones on the
     * latest completed start date. That restates [findLaterCompleted]; the spec resetting each listed one holds them.
     */
    suspend fun listResettable(seasonId: SeasonId): List<Tournament> =
        tx.read {
            val completed = TournamentFilter(seasonId = seasonId, statuses = setOf(TournamentStatus.Completed))
            val latestStart = tournamentRepository.findAll(completed).lastOrNull()?.startDate
            latestStart?.let { tournamentRepository.findAll(completed.copy(startsOn = it)) }.orEmpty()
        }

    /** Newest first, and not only what a reset accepts: several weeks can finalize between two admin visits. */
    suspend fun listImportWarnings(seasonId: SeasonId): List<EspnImportWarnings> =
        tx.read {
            val completed = TournamentFilter(seasonId = seasonId, statuses = setOf(TournamentStatus.Completed))
            val newestFirst = tournamentRepository.findAll(completed).sortedByDescending { it.startDate }.map { it.id }
            val stored = tournamentRepository.getImportWarnings(newestFirst)
            newestFirst.mapNotNull { stored[it] }
        }

    context(ctx: WriteTransactionContext)
    private fun persistEspnEventsIn(
        tournament: Tournament,
        events: List<EspnTournament>,
    ): ImportedEvents {
        if (tournament.pgaTournamentId != null) {
            val event =
                findLinkedEvent(events, tournament)
                    ?: return ImportedEvents(matches = emptyList(), warnings = emptyList())
            return ImportedEvents(matches = emptyList(), warnings = espnService.persistImportIn(tournament, event))
        }
        val completed = events.filter { it.completed }
        val matches = tournamentRepository.findByPgaTournamentIdsForUpdate(completed.map { it.espnId })
        val importableByEspnId = findImportableMatches(tournament, matches).associateBy { it.pgaTournamentId }
        val imports =
            completed.mapNotNull { event -> importableByEspnId[event.espnId]?.let { EventImport(it, event) } }
        val warnings = espnService.persistImportsIn(imports)
        return ImportedEvents(matches = imports.map(EventImport::tournament), warnings = warnings)
    }

    /**
     * Only [unlinked]'s own season is ordered by the season lock it holds, so a match elsewhere is skipped, not
     * written. A match is gated as its own finalize would be, and [unlinked] stays unfinalized, so a match starting
     * after it is skipped.
     */
    context(ctx: TransactionContext)
    private fun findImportableMatches(
        unlinked: Tournament,
        matches: List<Tournament>,
    ): List<Tournament> {
        if (matches.isEmpty()) return emptyList()
        val unfinalized =
            tournamentRepository.findAll(TournamentFilter(seasonId = unlinked.seasonId, statuses = UNFINALIZED))
        return matches.filter { match ->
            val skip = findMatchSkip(unlinked, match, unfinalized) ?: return@filter true
            val unlinkedId = unlinked.id.value
            val matchId = match.id.value
            log.warn { "cwfgw4k.finalize event=match-skipped reason=$skip tournament_id=$unlinkedId match_id=$matchId" }
            false
        }
    }
}

/** [matches] are the tournaments an unlinked finalize imported into; a linked one imports into itself alone. */
private data class ImportedEvents(
    val matches: List<Tournament>,
    val warnings: List<EspnImportWarnings>,
)

private val UNFINALIZED: Set<TournamentStatus> = setOf(TournamentStatus.Upcoming, TournamentStatus.InProgress)

/**
 * Sound only under findByIdForUpdate's season lock; read without it, as a report does, it is advisory, since a
 * sibling's finalize or reset can commit after the read.
 */
context(ctx: TransactionContext)
internal fun TournamentRepository.findEarlierUnfinalized(tournament: Tournament): List<Tournament> =
    findAll(
        TournamentFilter(
            seasonId = tournament.seasonId,
            statuses = UNFINALIZED,
            startsBefore = tournament.startDate,
        ),
    )

/** @see findEarlierUnfinalized */
context(ctx: TransactionContext)
private fun TournamentRepository.findLaterCompleted(tournament: Tournament): List<Tournament> =
    findAll(
        TournamentFilter(
            seasonId = tournament.seasonId,
            statuses = setOf(TournamentStatus.Completed),
            startsAfter = tournament.startDate,
        ),
    )

/** Logged by name as a skip's `reason=`, so a rename changes what a search of the logs matches. */
private enum class MatchSkip { OtherSeason, Completed, OutOfOrder }

private fun findMatchSkip(
    unlinked: Tournament,
    match: Tournament,
    unfinalized: List<Tournament>,
): MatchSkip? =
    when {
        match.seasonId != unlinked.seasonId -> MatchSkip.OtherSeason
        match.status == TournamentStatus.Completed -> MatchSkip.Completed
        unfinalized.any { it.startDate < match.startDate } -> MatchSkip.OutOfOrder
        else -> null
    }

/**
 * Thrown, not returned, from `tx.update`: the block commits on any normal return, an Err included, so only a
 * throw rolls the ESPN import back. Caught around `tx.update`; it never leaves the service.
 */
private class FinalizeAborted(val error: TournamentOpsError) : RuntimeException()

private fun ScoringError.toOpsError(tournament: Tournament): TournamentOpsError =
    when (this) {
        ScoringError.SeasonNotFound -> TournamentOpsError.SeasonNotFound(tournament.seasonId)
        ScoringError.TournamentNotFound -> TournamentOpsError.TournamentNotFound(tournament.id)
    }
