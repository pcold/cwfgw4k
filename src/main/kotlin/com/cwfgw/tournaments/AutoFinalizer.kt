package com.cwfgw.tournaments

import com.cwfgw.cache.RequestCache
import com.cwfgw.cache.clearAfterCommit
import com.cwfgw.result.Result
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private val log = KotlinLogging.logger {}

/** A failure only logs: the live read that asked has its answer already, and the next one asks again. */
class AutoFinalizer(
    private val opsService: TournamentOpsService,
    private val requestCache: RequestCache,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    // Tied to the JVM's lifetime, not a request's, so a client that hangs up does not cancel a finalize.
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    // Without it a burst of views would park a pool connection each on the season lock.
    private val inFlight: MutableSet<TournamentId> = ConcurrentHashMap.newKeySet()

    /** Returns at once, so a live read can call it before answering. */
    fun request(tournament: Tournament) {
        if (!inFlight.add(tournament.id)) return
        val logFailure =
            CoroutineExceptionHandler { _, failure ->
                log.warn(failure) { "cwfgw4k.finalize event=auto-failed tournament_id=${tournament.id.value}" }
            }
        scope.launch(logFailure) { finalize(tournament.id) }
            .invokeOnCompletion { inFlight.remove(tournament.id) }
    }

    private suspend fun finalize(tournamentId: TournamentId) {
        val id = tournamentId.value
        when (val outcome = opsService.autoFinalize(tournamentId)) {
            is Result.Ok -> {
                log.info { "cwfgw4k.finalize event=auto-finalized tournament_id=$id" }
                clearAfterCommit(requestCache)
            }
            is Result.Err ->
                if (outcome.error !is TournamentOpsError.TournamentFinalized) {
                    log.warn {
                        "cwfgw4k.finalize event=auto-refused tournament_id=$id error=${outcome.error::class.simpleName}"
                    }
                }
        }
    }
}
