package com.cwfgw.reports

import com.cwfgw.espn.EspnCompetitor
import com.cwfgw.espn.EspnStatus
import com.cwfgw.espn.EspnTournament
import com.cwfgw.espn.FakeEspnClient
import com.cwfgw.golfers.FakeGolferRepository
import com.cwfgw.leagues.LeagueId
import com.cwfgw.scoring.FakeScoringRepository
import com.cwfgw.seasons.CreateSeasonRequest
import com.cwfgw.seasons.FakeSeasonRepository
import com.cwfgw.seasons.SeasonId
import com.cwfgw.teams.FakeTeamRepository
import com.cwfgw.testing.FakeTransactor
import com.cwfgw.testing.noopTransactionContext
import com.cwfgw.testing.orFail
import com.cwfgw.testing.testEspnService
import com.cwfgw.tournaments.FakeTournamentRepository
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentId
import com.cwfgw.tournaments.TournamentStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private val SEASON_ID = SeasonId(UUID.fromString("00000000-0000-0000-0000-000000000aaa"))
private val VALSPAR = unfinalized("Valspar Championship", "2026-03-19")
private val MASTERS = unfinalized("The Masters", "2026-04-09")

private fun unfinalized(
    name: String,
    startDate: String,
): Tournament =
    Tournament(
        id = TournamentId(UUID.randomUUID()),
        pgaTournamentId = "espn-$name",
        name = name,
        seasonId = SEASON_ID,
        startDate = LocalDate.parse(startDate),
        endDate = LocalDate.parse(startDate).plusDays(3),
        courseName = null,
        status = TournamentStatus.Upcoming,
        purseAmount = null,
        payoutMultiplier = BigDecimal.ONE,
        week = null,
        isTeamEvent = false,
        createdAt = Instant.EPOCH,
    )

private val WINNER =
    EspnCompetitor(
        espnId = "9478",
        name = "Scottie Scheffler",
        order = 1,
        displayScore = "-10",
        scoreToPar = -10,
        totalStrokes = 278,
        roundScores = listOf(68, 70, 70, 70),
        position = 1,
        status = EspnStatus.Active,
        isTeamPartner = false,
        pairKey = null,
    )

private fun eventOf(
    tournament: Tournament,
    completed: Boolean,
    field: List<EspnCompetitor>,
): EspnTournament =
    EspnTournament(
        espnId = "espn-${tournament.name}",
        name = tournament.name,
        completed = completed,
        competitors = field,
        isTeamEvent = false,
    )

private class RequestFixture(
    tournaments: List<Tournament>,
    completed: Boolean = true,
    field: List<EspnCompetitor> = listOf(WINNER),
) {
    val requested = mutableListOf<String>()
    val service: WeeklyReportService

    init {
        val seasonRepo = FakeSeasonRepository(idFactory = { SEASON_ID })
        with(noopTransactionContext) {
            seasonRepo.create(
                CreateSeasonRequest(leagueId = LeagueId(UUID.randomUUID()), name = "2026 Season", seasonYear = 2026),
            )
        }
        val tournamentRepo = FakeTournamentRepository(initial = tournaments)
        val teamRepo = FakeTeamRepository()
        val golferRepo = FakeGolferRepository()
        val scoreboards =
            tournaments.associate {
                it.startDate to
                    listOf(eventOf(it, completed = completed, field = field))
            }
        val espnService =
            testEspnService(
                client = FakeEspnClient(scoreboards),
                seasonRepository = seasonRepo,
                golferRepository = golferRepo,
                teamRepository = teamRepo,
                tournamentRepository = tournamentRepo,
            )
        service =
            WeeklyReportService(
                seasonRepository = seasonRepo,
                tournamentRepository = tournamentRepo,
                teamRepository = teamRepo,
                golferRepository = golferRepo,
                scoringRepository = FakeScoringRepository(),
                liveOverlayService = LiveOverlayService(espnService, requestFinalize = { requested += it.name }),
                tx = FakeTransactor(),
            )
    }
}

private class LiveRead(
    val name: String,
    val of: suspend (WeeklyReportService, TournamentId) -> Unit,
)

private val LIVE_READS =
    listOf(
        LiveRead("getReport") { service, id -> service.getReport(SEASON_ID, id, live = true).orFail() },
        LiveRead("getRankings") { service, id -> service.getRankings(SEASON_ID, id, live = true).orFail() },
        LiveRead("getPlayerRankings") { service, id -> service.getPlayerRankings(SEASON_ID, id, live = true).orFail() },
    )

class LiveOverlayFinalizeRequestSpec : FunSpec({

    LIVE_READS.forEach { read ->
        test("${read.name} with live=true asks to finalize a linked tournament ESPN reports completed") {
            val fixture = RequestFixture(listOf(MASTERS))

            read.of(fixture.service, MASTERS.id)

            fixture.requested.distinct() shouldContainExactly listOf("The Masters")
        }

        test("${read.name} with live=true asks only for the earlier of two completed weeks") {
            val fixture = RequestFixture(listOf(VALSPAR, MASTERS))

            read.of(fixture.service, MASTERS.id)

            fixture.requested.distinct() shouldContainExactly listOf("Valspar Championship")
        }
    }

    test("a live report asks nothing while ESPN has the event in play") {
        val fixture = RequestFixture(listOf(MASTERS), completed = false)

        fixture.service.getReport(SEASON_ID, MASTERS.id, live = true).orFail().live shouldBe true

        fixture.requested.shouldBeEmpty()
    }

    test("a live report asks to finalize a completed event with no round scores, which previews as not started") {
        val fixture = RequestFixture(listOf(MASTERS), field = listOf(WINNER.copy(roundScores = emptyList())))

        fixture.service.getReport(SEASON_ID, MASTERS.id, live = true).orFail().awaitingTeeOff shouldBe true

        fixture.requested shouldContainExactly listOf("The Masters")
    }

    test("a live report asks nothing before anyone tees off") {
        val fixture =
            RequestFixture(listOf(MASTERS), completed = false, field = listOf(WINNER.copy(roundScores = emptyList())))

        fixture.service.getReport(SEASON_ID, MASTERS.id, live = true).orFail().awaitingTeeOff shouldBe true

        fixture.requested.shouldBeEmpty()
    }

    test("a live report asks nothing for a tournament reset without auto-finalize") {
        val fixture = RequestFixture(listOf(MASTERS.copy(autoFinalize = false)))

        fixture.service.getReport(SEASON_ID, MASTERS.id, live = true).orFail().live shouldBe true

        fixture.requested.shouldBeEmpty()
    }

    test("a live report asks nothing for an unlinked tournament") {
        val fixture = RequestFixture(listOf(MASTERS.copy(pgaTournamentId = null)))

        fixture.service.getReport(SEASON_ID, MASTERS.id, live = true).orFail()

        fixture.requested.shouldBeEmpty()
    }

    test("a live report asks nothing for a tournament behind an earlier one that waits for an admin") {
        val fixture = RequestFixture(listOf(VALSPAR.copy(pgaTournamentId = null), MASTERS))

        fixture.service.getReport(SEASON_ID, MASTERS.id, live = true).orFail().live shouldBe true

        fixture.requested.shouldBeEmpty()
    }

    test("a live scorecard read asks nothing, since the report it was opened from already has") {
        val fixture = RequestFixture(listOf(MASTERS))

        fixture.service.getScorecards(SEASON_ID, MASTERS.id, ScorecardKey(WINNER.espnId), live = true).orFail()

        fixture.requested.shouldBeEmpty()
    }

    test("a report without live=true asks nothing") {
        val fixture = RequestFixture(listOf(MASTERS))

        fixture.service.getReport(SEASON_ID, MASTERS.id).orFail()

        fixture.requested.shouldBeEmpty()
    }
})
