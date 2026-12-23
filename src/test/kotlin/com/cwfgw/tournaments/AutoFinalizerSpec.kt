package com.cwfgw.tournaments

import ch.qos.logback.classic.Level
import com.cwfgw.cache.FakeCacheRepository
import com.cwfgw.cache.RequestCache
import com.cwfgw.espn.EspnTournament
import com.cwfgw.espn.FakeEspnClient
import com.cwfgw.leagues.LeagueId
import com.cwfgw.scoring.FakeScoringRepository
import com.cwfgw.scoring.ScoringService
import com.cwfgw.seasons.CreateSeasonRequest
import com.cwfgw.seasons.FakeSeasonRepository
import com.cwfgw.seasons.SeasonId
import com.cwfgw.teams.FakeTeamRepository
import com.cwfgw.testing.CapturedLogs
import com.cwfgw.testing.FakeTransactor
import com.cwfgw.testing.captureLogs
import com.cwfgw.testing.noopTransactionContext
import com.cwfgw.testing.testEspnService
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineDispatcher
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

private val SEASON_ID = SeasonId(UUID.fromString("00000000-0000-0000-0000-000000000aaa"))
private val MASTERS = linked("The Masters")
private val CORALES = linked("Corales Puntacana")

private fun linked(name: String): Tournament =
    Tournament(
        id = TournamentId(UUID.randomUUID()),
        pgaTournamentId = "espn-$name",
        name = name,
        seasonId = SEASON_ID,
        startDate = LocalDate.parse("2026-04-09"),
        endDate = LocalDate.parse("2026-04-12"),
        courseName = null,
        status = TournamentStatus.Upcoming,
        purseAmount = null,
        payoutMultiplier = BigDecimal.ONE,
        week = null,
        isTeamEvent = false,
        createdAt = Instant.EPOCH,
    )

/** Nothing launched runs until [runHeld], so a spec sees what a request started before any of it has happened. */
private class HeldDispatcher : CoroutineDispatcher() {
    private val held = ConcurrentLinkedQueue<Runnable>()
    val waiting: Int get() = held.size

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        held += block
    }

    fun runHeld() = generateSequence { held.poll() }.forEach { it.run() }
}

private class FinalizerFixture {
    val dispatcher = HeldDispatcher()
    private val tournaments = FakeTournamentRepository(initial = listOf(MASTERS, CORALES))
    val finalizer: AutoFinalizer

    init {
        val tx = FakeTransactor()
        val seasons = FakeSeasonRepository(idFactory = { SEASON_ID })
        with(noopTransactionContext) {
            seasons.create(
                CreateSeasonRequest(leagueId = LeagueId(UUID.randomUUID()), name = "2026 Season", seasonYear = 2026),
            )
        }
        val scores = FakeScoringRepository()
        val teams = FakeTeamRepository()
        val scoreboard =
            listOf(MASTERS, CORALES).map { tournament ->
                EspnTournament(
                    espnId = "espn-${tournament.name}",
                    name = tournament.name,
                    completed = true,
                    competitors = emptyList(),
                    isTeamEvent = false,
                )
            }
        val ops =
            TournamentOpsService(
                tournamentRepository = tournaments,
                scoringService = ScoringService(scores, seasons, tournaments, teams),
                scoringRepository = scores,
                espnService =
                    testEspnService(
                        client = FakeEspnClient(mapOf(MASTERS.startDate to scoreboard)),
                        seasonRepository = seasons,
                        teamRepository = teams,
                        tournamentRepository = tournaments,
                        tx = tx,
                    ),
                tx = tx,
            )
        val cache = RequestCache(FakeCacheRepository(), tx, "auto-finalizer", defaultTtl = Duration.ofMinutes(5))
        finalizer = AutoFinalizer(ops, cache, dispatcher)
    }

    fun statusOf(tournament: Tournament): TournamentStatus? =
        with(noopTransactionContext) { tournaments.findById(tournament.id) }?.status
}

private fun CapturedLogs.finalizeLines(): List<Pair<Level, String>> =
    events()
        .filter { it.formattedMessage.startsWith("cwfgw4k.finalize") }
        .map { it.level to it.formattedMessage }

class AutoFinalizerSpec : FunSpec({

    test("a burst of requests for one tournament returns before anything runs and starts one finalize") {
        val fixture = FinalizerFixture()

        repeat(3) { fixture.finalizer.request(MASTERS) }

        fixture.dispatcher.waiting shouldBe 1
        fixture.statusOf(MASTERS) shouldBe TournamentStatus.Upcoming
        fixture.dispatcher.runHeld()
        fixture.statusOf(MASTERS) shouldBe TournamentStatus.Completed
    }

    test("a request for one tournament does not hold back another's") {
        val fixture = FinalizerFixture()

        listOf(MASTERS, CORALES).forEach(fixture.finalizer::request)

        fixture.dispatcher.waiting shouldBe 2
    }

    test("a request after an earlier one ended runs again, and finding the tournament finalized warns of nothing") {
        val fixture = FinalizerFixture()
        captureLogs { logs ->
            repeat(2) {
                fixture.finalizer.request(MASTERS)
                fixture.dispatcher.waiting shouldBe 1
                fixture.dispatcher.runHeld()
            }

            logs.finalizeLines() shouldContainExactly
                listOf(Level.INFO to "cwfgw4k.finalize event=auto-finalized tournament_id=${MASTERS.id.value}")
        }
    }
})
