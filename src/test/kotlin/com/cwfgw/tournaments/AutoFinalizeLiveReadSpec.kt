package com.cwfgw.tournaments

import ch.qos.logback.classic.Level
import com.cwfgw.cache.CacheRepository
import com.cwfgw.cache.RequestCache
import com.cwfgw.db.Transactor
import com.cwfgw.db.WriteTransactionContext
import com.cwfgw.espn.EspnClient
import com.cwfgw.espn.EspnCompetitor
import com.cwfgw.espn.EspnImportWarnings
import com.cwfgw.espn.EspnService
import com.cwfgw.espn.EspnStatus
import com.cwfgw.espn.EspnTournament
import com.cwfgw.espn.EspnUpstreamException
import com.cwfgw.espn.FakeEspnClient
import com.cwfgw.golfers.CreateGolferRequest
import com.cwfgw.golfers.GolferId
import com.cwfgw.golfers.GolferRepository
import com.cwfgw.reports.LiveOverlayService
import com.cwfgw.reports.WeeklyReport
import com.cwfgw.reports.WeeklyReportService
import com.cwfgw.result.Result
import com.cwfgw.scoring.FantasyScore
import com.cwfgw.scoring.FantasyScoreId
import com.cwfgw.scoring.ScoringRepository
import com.cwfgw.scoring.ScoringService
import com.cwfgw.scoring.UpsertScore
import com.cwfgw.seasons.SeasonRepository
import com.cwfgw.teams.NewRosterEntry
import com.cwfgw.teams.TeamRepository
import com.cwfgw.testing.CapturedLogs
import com.cwfgw.testing.Pause
import com.cwfgw.testing.captureLogs
import com.cwfgw.testing.orFail
import com.cwfgw.testing.postgresHarness
import com.cwfgw.testing.seedTeams
import com.cwfgw.testing.seedTournament
import com.cwfgw.testing.testEspnService
import com.cwfgw.tournamentLinks.TournamentLinkRepository
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private const val EVENT_ESPN_ID = "401580999"
private const val ROSTERED_WINNER_ESPN_ID = "9478"
private const val UNSEEN_RUNNER_UP_ESPN_ID = "3470"
private val JOB_DEADLINE = 10.seconds

class AutoFinalizeLiveReadSpec : FunSpec({

    val postgres = postgresHarness()
    val tx = Transactor(postgres.dsl, postgres.maxPoolSize)

    test("a live read of a completed event ends with the results and scores the admin's finalize writes") {
        val event = tx.update { seedRosteredEvent() }
        val admin = opsService(tx, scoreboardOf(event))
        admin.finalizeAndReport(event.id).orFail()
        val byHand = tx.outcomeOf(event)
        admin.resetTournament(event.id).orFail()
        val app = LiveApp(tx, event)

        app.view().live shouldBe true

        app.awaitFinalize()
        tx.outcomeOf(event) shouldBe byHand
        byHand.tournament.status shouldBe TournamentStatus.Completed
        byHand.results shouldHaveSize 2
        byHand.scores shouldHaveSize 1
    }

    test("two instances finalizing one tournament at once import it once, the second waiting on the first's lock") {
        val event = tx.update { seedRosteredEvent() }
        val pause = Pause()
        val imports = AtomicInteger()
        val first = LiveApp(tx, event, tournaments = HookedTournamentRepository(imports, onLock = pause::hold))
        val second = LiveApp(tx, event, tournaments = HookedTournamentRepository(imports))

        val waited =
            coroutineScope {
                first.view()
                val (contender, waited) =
                    pause.contend(postgres) {
                        async {
                            second.view()
                            second.awaitFinalize()
                        }
                    }
                contender.await()
                waited
            }
        first.awaitFinalize()

        imports.get() shouldBe 1
        val outcome = tx.outcomeOf(event)
        outcome.tournament.status shouldBe TournamentStatus.Completed
        outcome.results shouldHaveSize 2
        outcome.scores shouldHaveSize 1
        waited shouldBe true
    }

    test("the warnings of a finalize nobody watched are there for an admin to list") {
        val event = tx.update { seedRosteredEvent() }
        val app = LiveApp(tx, event)

        app.view()
        app.awaitFinalize()

        val stored = opsService(tx, scoreboardOf(event)).listImportWarnings(event.seasonId).single()
        stored.tournamentId shouldBe event.id
        stored.createdGolfers.map { it.pgaPlayerId } shouldBe listOf(UNSEEN_RUNNER_UP_ESPN_ID)
    }

    test("a reset without auto-finalize landing between the read and the finalize wins") {
        val event = tx.update { seedRosteredEvent() }
        val admin = opsService(tx, scoreboardOf(event))
        val resetMidFetch =
            HookedEspnClient(scoreboardOf(event)) { admin.resetTournament(event.id, autoFinalize = false).orFail() }
        val app = LiveApp(tx, event, finalizeClient = resetMidFetch)

        app.view()
        app.awaitFinalize()

        tx.shouldHoldNothingImportedFor(event)
    }

    listOf(
        "whose auto-finalize flag is off" to Refused(autoFinalize = false),
        "with no ESPN event" to Refused(espnId = null),
        "ESPN has in play" to Refused(completed = false),
        "missing from its day's scoreboard" to Refused(espnId = "401580998"),
    ).forEach { (state, refused) ->
        test("autoFinalize refuses a tournament $state, which an admin's finalize accepts") {
            val event = tx.update { seedRosteredEvent(refused.espnId) }
            tx.update { TournamentRepository().reset(event.id, autoFinalize = refused.autoFinalize) }
            val ops = opsService(tx, scoreboardOf(event, completed = refused.completed))

            ops.autoFinalize(event.id) shouldBe Result.Err(TournamentOpsError.NotAutoFinalizable(event.id))

            tx.shouldHoldNothingImportedFor(event)
            ops.finalizeAndReport(event.id).orFail()
        }
    }

    test("autoFinalize refuses a tournament behind an unfinalized one") {
        val event = tx.update { seedRosteredEvent() }
        val earlier = tx.update { seedWeekBefore(event) }

        opsService(tx, scoreboardOf(event)).autoFinalize(event.id) shouldBe
            Result.Err(TournamentOpsError.OutOfOrder(TournamentOpsError.Action.Finalize, listOf(earlier)))

        tx.shouldHoldNothingImportedFor(event)
    }

    FAILURES.forEach { failure ->
        test("a finalize that ${failure.name} leaves the live report alone, warns, and a later view retries") {
            val event = tx.update { seedRosteredEvent() }
            val withoutAuto = reportService(tx, scoreboardOf(event), requestFinalize = {})
            val expected = withoutAuto.getReport(event.seasonId, event.id, live = true).orFail()
            val app = failure.appOver(tx, event)

            captureLogs { logs ->
                runBlocking {
                    app.view() shouldBe expected

                    eventually(JOB_DEADLINE) { logs.finalizeWarnings().single() shouldContain failure.logged }
                    tx.shouldHoldNothingImportedFor(event)
                    eventually(JOB_DEADLINE) {
                        app.view()
                        tx.outcomeOf(event).tournament.status shouldBe TournamentStatus.Completed
                    }
                }
            }
        }
    }
})

private class Refused(
    val espnId: String? = EVENT_ESPN_ID,
    val autoFinalize: Boolean = true,
    val completed: Boolean = true,
)

private class Failure(
    val name: String,
    val logged: String,
    val appOver: (Transactor, Tournament) -> LiveApp,
)

private val FAILURES =
    listOf(
        Failure("cannot reach ESPN", logged = "event=auto-refused") { tx, event ->
            val down = once { throw EspnUpstreamException(status = 503, message = "ESPN is down") }
            LiveApp(tx, event, finalizeClient = HookedEspnClient(scoreboardOf(event), down))
        },
        Failure("throws while scoring", logged = "event=auto-failed") { tx, event ->
            LiveApp(tx, event, scores = ThrowingOnceScoringRepository(ScoringRepository()))
        },
        Failure("is refused", logged = "StartDateChanged") { tx, event ->
            val moved = UpdateTournamentRequest(startDate = event.startDate.plusDays(1))
            val move = once { tx.update { TournamentRepository().update(event.id, moved) } }
            LiveApp(tx, event, finalizeClient = HookedEspnClient(scoreboardOf(event), move))
        },
    )

private fun once(action: suspend () -> Unit): suspend () -> Unit {
    val done = AtomicBoolean()
    return { if (done.compareAndSet(false, true)) action() }
}

/** One server instance as a live read sees it. [finalizeClient] fails the finalize without failing the read. */
private class LiveApp(
    tx: Transactor,
    private val event: Tournament,
    finalizeClient: EspnClient = scoreboardOf(event),
    tournaments: TournamentRepository = TournamentRepository(),
    scores: ScoringRepository = ScoringRepository(),
) {
    private val finalizeTx = SignallingTransactor(tx)
    private val autoFinalizer =
        AutoFinalizer(
            opsService(finalizeTx, finalizeClient, tournaments, scores),
            RequestCache(CacheRepository(), tx, "auto-finalize", defaultTtl = Duration.ofMinutes(5)),
        )
    private val reports = reportService(tx, scoreboardOf(event), autoFinalizer::request)

    suspend fun view(): WeeklyReport = reports.getReport(event.seasonId, event.id, live = true).orFail()

    suspend fun awaitFinalize() = withTimeout(JOB_DEADLINE) { finalizeTx.updated.await() }
}

/** [updated] completes once a write transaction has ended, whichever way: finalize opens exactly one. */
private class SignallingTransactor(
    private val delegate: Transactor,
) : Transactor by delegate {
    val updated = CompletableDeferred<Unit>()

    override suspend fun <A> update(block: context(WriteTransactionContext) () -> A): A =
        try {
            delegate.update(block)
        } finally {
            updated.complete(Unit)
        }
}

private class HookedTournamentRepository(
    private val imports: AtomicInteger,
    private val delegate: TournamentRepository = TournamentRepository(),
    private val onLock: () -> Unit = {},
) : TournamentRepository by delegate {
    context(ctx: WriteTransactionContext)
    override fun findByIdForUpdate(id: TournamentId): Tournament? = delegate.findByIdForUpdate(id).also { onLock() }

    context(ctx: WriteTransactionContext)
    override fun storeImportWarnings(warnings: EspnImportWarnings) {
        imports.incrementAndGet()
        delegate.storeImportWarnings(warnings)
    }
}

private class ThrowingOnceScoringRepository(
    private val delegate: ScoringRepository,
) : ScoringRepository by delegate {
    private val thrown = AtomicBoolean()

    context(ctx: WriteTransactionContext)
    override fun upsertScore(record: UpsertScore): FantasyScore {
        check(thrown.getAndSet(true)) {
            "Forced rollback in test: first upsertScore throws"
        }
        return delegate.upsertScore(record)
    }
}

private class HookedEspnClient(
    private val delegate: EspnClient,
    private val duringFetch: suspend () -> Unit,
) : EspnClient by delegate {
    override suspend fun fetchScoreboard(date: LocalDate): List<EspnTournament> {
        duringFetch()
        return delegate.fetchScoreboard(date)
    }
}

private fun espnServiceOver(
    tx: Transactor,
    client: EspnClient,
): EspnService =
    testEspnService(
        client = client,
        seasonRepository = SeasonRepository(),
        golferRepository = GolferRepository(),
        teamRepository = TeamRepository(),
        tournamentRepository = TournamentRepository(),
        linkRepository = TournamentLinkRepository(),
        tx = tx,
    )

private fun opsService(
    tx: Transactor,
    client: EspnClient,
    tournaments: TournamentRepository = TournamentRepository(),
    scores: ScoringRepository = ScoringRepository(),
): TournamentOpsService =
    TournamentOpsService(
        tournamentRepository = tournaments,
        scoringService = ScoringService(scores, SeasonRepository(), TournamentRepository(), TeamRepository()),
        scoringRepository = scores,
        espnService = espnServiceOver(tx, client),
        tx = tx,
    )

private fun reportService(
    tx: Transactor,
    client: EspnClient,
    requestFinalize: (Tournament) -> Unit,
): WeeklyReportService =
    WeeklyReportService(
        seasonRepository = SeasonRepository(),
        tournamentRepository = TournamentRepository(),
        teamRepository = TeamRepository(),
        golferRepository = GolferRepository(),
        scoringRepository = ScoringRepository(),
        liveOverlayService = LiveOverlayService(espnServiceOver(tx, client), requestFinalize),
        tx = tx,
    )

/** What a finalize wrote, without the row ids and timestamps a second one writes afresh. */
private data class Outcome(
    val tournament: Tournament,
    val results: List<TournamentResult>,
    val scorecards: Map<GolferId, List<RoundScorecard>>,
    val scores: List<FantasyScore>,
)

private val ANY_ID = UUID(0L, 0L)

private suspend fun Transactor.outcomeOf(event: Tournament): Outcome =
    read {
        val tournaments = TournamentRepository()
        Outcome(
            tournament = checkNotNull(tournaments.findById(event.id)),
            results = tournaments.getResults(event.id).map { it.copy(id = TournamentResultId(ANY_ID)) },
            scorecards = tournaments.getScorecards(event.id),
            scores =
                ScoringRepository().getScores(event.seasonId, event.id)
                    .map { it.copy(id = FantasyScoreId(ANY_ID), calculatedAt = Instant.EPOCH) },
        )
    }

private suspend fun Transactor.shouldHoldNothingImportedFor(event: Tournament) {
    val outcome = outcomeOf(event)
    outcome.tournament.status shouldBe TournamentStatus.Upcoming
    outcome.results.shouldBeEmpty()
    outcome.scores.shouldBeEmpty()
    get { GolferRepository().findByPgaPlayerId(UNSEEN_RUNNER_UP_ESPN_ID) } shouldBe null
}

private fun CapturedLogs.finalizeWarnings(): List<String> =
    events()
        .filter { it.level == Level.WARN }
        .map { it.formattedMessage }
        .filter { it.startsWith("cwfgw4k.finalize") }

/** The runner-up has no golfer row, so the import creates one: a write a refused finalize must not make. */
context(ctx: WriteTransactionContext)
private fun seedRosteredEvent(espnId: String? = EVENT_ESPN_ID): Tournament {
    val event = checkNotNull(TournamentRepository().findById(seedTournament(pgaTournamentId = espnId)))
    val winner =
        GolferRepository().create(
            CreateGolferRequest(pgaPlayerId = ROSTERED_WINNER_ESPN_ID, firstName = "Scottie", lastName = "Scheffler"),
        )
    TeamRepository().addToRoster(seedTeams(event.seasonId).first(), NewRosterEntry(golferId = winner.id))
    return event
}

context(ctx: WriteTransactionContext)
private fun seedWeekBefore(event: Tournament): Tournament =
    TournamentRepository().create(
        NewTournament(
            name = "RBC Heritage",
            seasonId = event.seasonId,
            startDate = event.startDate.minusWeeks(1),
            endDate = event.endDate.minusWeeks(1),
        ),
    )

/** Listed on the day after too, where one failure moves the tournament. */
private fun scoreboardOf(
    event: Tournament,
    completed: Boolean = true,
): EspnClient {
    val scoreboard =
        listOf(
            EspnTournament(
                espnId = EVENT_ESPN_ID,
                name = event.name,
                completed = completed,
                competitors =
                    listOf(
                        finisher(ROSTERED_WINNER_ESPN_ID, "Scottie Scheffler", position = 1),
                        finisher(UNSEEN_RUNNER_UP_ESPN_ID, "Rory McIlroy", position = 2),
                    ),
                isTeamEvent = false,
            ),
        )
    return FakeEspnClient(mapOf(event.startDate to scoreboard, event.startDate.plusDays(1) to scoreboard))
}

private fun finisher(
    espnId: String,
    name: String,
    position: Int,
): EspnCompetitor =
    EspnCompetitor(
        espnId = espnId,
        name = name,
        order = position,
        displayScore = "-12",
        scoreToPar = -12,
        totalStrokes = 276,
        roundScores = listOf(69, 69, 69, 69),
        position = position,
        status = EspnStatus.Active,
        isTeamPartner = false,
        pairKey = null,
    )
