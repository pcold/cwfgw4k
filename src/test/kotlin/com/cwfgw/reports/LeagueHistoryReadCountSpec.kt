package com.cwfgw.reports

import com.cwfgw.db.Transactor
import com.cwfgw.db.WriteTransactionContext
import com.cwfgw.espn.FakeEspnClient
import com.cwfgw.golfers.GolferRepository
import com.cwfgw.leagues.LeagueId
import com.cwfgw.scoring.ScoreBreakdown
import com.cwfgw.scoring.ScoringRepository
import com.cwfgw.scoring.UpsertScore
import com.cwfgw.seasons.SeasonRepository
import com.cwfgw.teams.TeamRepository
import com.cwfgw.testing.PostgresHarness
import com.cwfgw.testing.postgresHarness
import com.cwfgw.testing.seedGolfer
import com.cwfgw.testing.seedLeague
import com.cwfgw.testing.seedLeagueSeason
import com.cwfgw.testing.seedRosteredTeam
import com.cwfgw.testing.seedTournament
import com.cwfgw.testing.testEspnService
import com.cwfgw.tournaments.TournamentRepository
import com.cwfgw.tournaments.TournamentStatus
import com.cwfgw.tournaments.UpdateTournamentRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.impl.DefaultExecuteListenerProvider
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger

/** Counts SQL statements rather than repository calls, so a loop inside a repository read shows too. */
private class StatementCounter : ExecuteListener {
    val statements = AtomicInteger()

    override fun executeStart(ctx: ExecuteContext) {
        statements.incrementAndGet()
    }
}

private data class CountedHistory(
    val history: LeagueHistory,
    val statements: Int,
)

private suspend fun PostgresHarness.countedHistory(leagueId: LeagueId): CountedHistory {
    val counter = StatementCounter()
    val countedDsl = dsl.configuration().derive(DefaultExecuteListenerProvider(counter)).dsl()
    val service =
        WeeklyReportService(
            seasonRepository = SeasonRepository(),
            tournamentRepository = TournamentRepository(),
            teamRepository = TeamRepository(),
            golferRepository = GolferRepository(),
            scoringRepository = ScoringRepository(),
            liveOverlayService = LiveOverlayService(testEspnService(client = FakeEspnClient()), requestFinalize = {}),
            tx = Transactor(countedDsl, maxPoolSize),
        )
    val history = service.getLeagueHistory(leagueId)
    return CountedHistory(history, counter.statements.get())
}

context(ctx: WriteTransactionContext)
private fun seedFinishedSeason(
    leagueId: LeagueId,
    year: Int,
    winnings: Int,
) {
    val seasonId = seedLeagueSeason(leagueId, seasonYear = year, seasonNumber = 1)
    val tournamentId = seedTournament(seasonId, name = "Masters $year", pgaTournamentId = null)
    TournamentRepository().update(tournamentId, UpdateTournamentRequest(status = TournamentStatus.Completed))
    val golfer = seedGolfer(firstName = "Scottie", lastName = "Scheffler $year")
    val winner = seedRosteredTeam(seasonId, listOf(golfer.id))
    seedRosteredTeam(seasonId, golferIds = emptyList())
    val amount = BigDecimal(winnings)
    ScoringRepository().upsertScore(
        UpsertScore(
            seasonId = seasonId,
            teamId = winner,
            tournamentId = tournamentId,
            golferId = golfer.id,
            breakdown =
                ScoreBreakdown(
                    position = 1,
                    numTied = 1,
                    basePayout = amount,
                    ownershipPct = BigDecimal(100),
                    payout = amount,
                    multiplier = BigDecimal.ONE,
                ),
        ),
    )
}

class LeagueHistoryReadCountSpec : FunSpec({
    val postgres = postgresHarness()
    val tx = Transactor(postgres.dsl, postgres.maxPoolSize)

    test("a league's history takes as many statements for four finished seasons as for one") {
        val (newcomer, veteran) =
            tx.update {
                val newcomer = seedLeague("Newcomer")
                val veteran = seedLeague("Veteran")
                seedFinishedSeason(newcomer, year = 2026, winnings = 18)
                (2023..2026).forEach { year -> seedFinishedSeason(veteran, year, winnings = year - 2000) }
                newcomer to veteran
            }

        val short = postgres.countedHistory(newcomer)
        val long = postgres.countedHistory(veteran)

        short.history.winnings() shouldContainExactly listOf(2026 to 18)
        long.history.winnings() shouldContainExactly listOf(2026 to 26, 2025 to 25, 2024 to 24, 2023 to 23)
        short.statements shouldBeGreaterThan 0
        long.statements shouldBe short.statements
    }
})

private fun LeagueHistory.winnings(): List<Pair<Int, Int>> =
    seasons.map { season -> season.seasonYear to season.standings.maxOf { it.subtotal }.toInt() }
