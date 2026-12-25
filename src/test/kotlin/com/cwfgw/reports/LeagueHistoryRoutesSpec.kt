package com.cwfgw.reports

import com.cwfgw.golfers.GolferId
import com.cwfgw.leagues.LeagueId
import com.cwfgw.scoring.FantasyScore
import com.cwfgw.scoring.FantasyScoreId
import com.cwfgw.seasons.Season
import com.cwfgw.seasons.SeasonId
import com.cwfgw.seasons.SeasonRules
import com.cwfgw.teams.RosterEntry
import com.cwfgw.teams.RosterEntryId
import com.cwfgw.teams.Team
import com.cwfgw.teams.TeamId
import com.cwfgw.testing.ApiFixture
import com.cwfgw.testing.apiTest
import com.cwfgw.testing.seedScores
import com.cwfgw.testing.seedSeasons
import com.cwfgw.testing.seedTeams
import com.cwfgw.testing.seedTournaments
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentId
import com.cwfgw.tournaments.TournamentStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private val LEAGUE_ID = LeagueId(UUID.fromString("00000000-0000-0000-0000-000000000111"))
private val OTHER_LEAGUE_ID = LeagueId(UUID.fromString("00000000-0000-0000-0000-000000000222"))

private const val FIRST_ROUND = 1
private const val SIDE_BET_ROUND = 5

/** [winnings] earned by the [SIDE_BET_ROUND] pick count toward the bet as well as the week. */
private data class Entrant(
    val owner: String,
    val winnings: Int = 0,
    val earningRound: Int = FIRST_ROUND,
)

private class SeededSeason(
    year: Int,
    val entrants: List<Entrant>,
    val statuses: List<TournamentStatus> = listOf(TournamentStatus.Completed),
    val sideBetAmount: Int = 15,
    leagueId: LeagueId = LEAGUE_ID,
) {
    val season =
        Season(
            id = SeasonId(UUID.randomUUID()),
            leagueId = leagueId,
            name = "Spring",
            seasonYear = year,
            seasonNumber = 1,
            tieFloor = BigDecimal.ONE,
            sideBetAmount = BigDecimal(sideBetAmount),
            maxTeams = 13,
            createdAt = Instant.EPOCH,
            updatedAt = Instant.EPOCH,
        )

    val rules: SeasonRules =
        SeasonRules.defaults().copy(sideBetRounds = listOf(SIDE_BET_ROUND), sideBetAmount = BigDecimal(sideBetAmount))

    val tournaments: List<Tournament> =
        statuses.mapIndexed { index, status ->
            val start = LocalDate.of(year, 1, 15).plusWeeks(index.toLong())
            Tournament(
                id = TournamentId(UUID.randomUUID()),
                pgaTournamentId = null,
                name = "Event ${index + 1}",
                seasonId = season.id,
                startDate = start,
                endDate = start.plusDays(3),
                courseName = null,
                status = status,
                purseAmount = null,
                payoutMultiplier = BigDecimal.ONE,
                week = "${index + 1}",
                isTeamEvent = false,
                createdAt = Instant.EPOCH,
            )
        }

    private val teamsByEntrant: List<Pair<Entrant, Team>> =
        entrants.mapIndexed { index, entrant ->
            entrant to
                Team(
                    id = TeamId(UUID.randomUUID()),
                    seasonId = season.id,
                    ownerName = entrant.owner,
                    teamName = "$year ${entrant.owner} ${index + 1}",
                    teamNumber = index + 1,
                    createdAt = Instant.EPOCH,
                    updatedAt = Instant.EPOCH,
                )
        }

    val teams: List<Team> = teamsByEntrant.map { (_, team) -> team }

    // Every team holds a side-bet pick: the standings don't charge a losing team that has none.
    val rosters: List<RosterEntry> =
        teams.flatMap { team ->
            listOf(FIRST_ROUND, SIDE_BET_ROUND).map { round ->
                RosterEntry(
                    id = RosterEntryId(UUID.randomUUID()),
                    teamId = team.id,
                    golferId = GolferId(UUID.randomUUID()),
                    acquiredVia = "draft",
                    draftRound = round,
                    ownershipPct = BigDecimal(100),
                    acquiredAt = Instant.EPOCH,
                )
            }
        }

    val scores: List<FantasyScore> =
        teamsByEntrant
            .filter { (entrant, _) -> entrant.winnings > 0 }
            .flatMap { (entrant, team) ->
                val earner = rosters.single { it.teamId == team.id && it.draftRound == entrant.earningRound }
                tournaments
                    .filter { it.status == TournamentStatus.Completed }
                    .map { tournament -> scoreOf(entrant, earner, tournament) }
            }

    private fun scoreOf(
        entrant: Entrant,
        pick: RosterEntry,
        tournament: Tournament,
    ): FantasyScore =
        FantasyScore(
            id = FantasyScoreId(UUID.randomUUID()),
            seasonId = season.id,
            teamId = pick.teamId,
            tournamentId = tournament.id,
            golferId = pick.golferId,
            points = BigDecimal(entrant.winnings),
            position = 1,
            numTied = 1,
            basePayout = BigDecimal(entrant.winnings),
            ownershipPct = BigDecimal(100),
            payout = BigDecimal(entrant.winnings),
            multiplier = BigDecimal.ONE,
            calculatedAt = Instant.EPOCH,
        )
}

private fun seededWith(vararg seeded: SeededSeason): ApiFixture.() -> Unit =
    {
        seedSeasons(
            *seeded.map(SeededSeason::season).toTypedArray(),
            customRules = seeded.associate { it.season.id to it.rules },
        )
        seedTournaments(*seeded.flatMap(SeededSeason::tournaments).toTypedArray())
        seedTeams(teams = seeded.flatMap(SeededSeason::teams), roster = seeded.flatMap(SeededSeason::rosters))
        seedScores(*seeded.flatMap(SeededSeason::scores).toTypedArray())
    }

private suspend fun HttpClient.history(leagueId: LeagueId = LEAGUE_ID): LeagueHistory =
    get("/api/v1/leagues/${leagueId.value}/history").body()

private data class Money(
    val name: String,
    val subtotal: BigDecimal,
    val sideBets: BigDecimal,
    val totalCash: BigDecimal,
)

// BigDecimal equality compares scale, which no total promises.
private fun money(
    name: String,
    subtotal: BigDecimal,
    sideBets: BigDecimal,
    totalCash: BigDecimal,
): Money = Money(name, subtotal.stripTrailingZeros(), sideBets.stripTrailingZeros(), totalCash.stripTrailingZeros())

private fun SeasonHistory.money(): List<Money> =
    standings.map { money(it.teamName, it.subtotal, it.sideBets, it.totalCash) }

private fun SeasonHistory.champions(): List<String> = standings.filter { it.champion }.map { it.teamName }

/** The title goes to BOB on the side bet, though ANN won more in the weeks: 9 to 36, with CAL 45 down. */
private fun season2025(): SeededSeason =
    SeededSeason(
        year = 2025,
        entrants =
            listOf(
                Entrant("ANN", winnings = 18),
                Entrant("BOB", winnings = 12, earningRound = SIDE_BET_ROUND),
                Entrant("CAL"),
            ),
    )

/** Two events and a smaller stake than [season2025], and a field CAL left and DEE joined. */
private fun season2026(): SeededSeason =
    SeededSeason(
        year = 2026,
        entrants =
            listOf(
                Entrant("ANN", winnings = 18, earningRound = SIDE_BET_ROUND),
                Entrant("BOB"),
                Entrant("DEE", winnings = 10),
            ),
        statuses = listOf(TournamentStatus.Completed, TournamentStatus.Completed),
        sideBetAmount = 10,
    )

class LeagueHistoryRoutesSpec : FunSpec({

    test("each season's totals equal that season's own standings and season report, newest season first") {
        val earlier = season2025()
        val later = season2026()

        apiTest(seededWith(earlier, later)) { client ->
            val history = client.history()

            history.seasons.map { it.seasonId } shouldContainExactly listOf(later.season.id, earlier.season.id)
            history.seasons.forEach { season ->
                val path = "/api/v1/seasons/${season.seasonId.value}"
                val rankings: Rankings = client.get("$path/rankings").body()
                val report: WeeklyReport = client.get("$path/report").body()

                season.money() shouldContainExactly
                    rankings.teams.map { money(it.teamName, it.subtotal, it.sideBets, it.totalCash) }
                season.money().sortedBy { it.name } shouldContainExactly
                    report.teams
                        .map { money(it.teamName, it.subtotal, it.sideBets, it.totalCash) }
                        .sortedBy { it.name }
            }
        }
    }

    test("a score on another season's tournament leaves its own season's totals alone") {
        val earlier = season2025()
        val later = season2026()
        val loser = earlier.teams.single { it.ownerName == "CAL" }
        val pick = earlier.rosters.single { it.teamId == loser.id && it.draftRound == SIDE_BET_ROUND }
        val stray =
            earlier.scores.first().copy(
                id = FantasyScoreId(UUID.randomUUID()),
                teamId = loser.id,
                golferId = pick.golferId,
                tournamentId = later.tournaments.first().id,
            )
        val seedWithStray: ApiFixture.() -> Unit = {
            seededWith(earlier, later)()
            seedScores(*(earlier.scores + later.scores + stray).toTypedArray())
        }

        apiTest(seedWithStray) { client ->
            val totals = client.history().seasons.single { it.seasonYear == 2025 }.standings

            totals.map { it.ownerName to it.totalCash.toInt() } shouldContainExactly
                listOf("BOB" to 36, "ANN" to 9, "CAL" to -45)
        }
    }

    test("the all-time table sums each owner's seasons, best total first") {
        apiTest(seededWith(season2025(), season2026())) { client ->
            val owners = client.history().owners

            owners.map { money(it.ownerName, it.subtotal, it.sideBets, it.totalCash) } shouldContainExactly
                listOf(
                    money("ANN", subtotal = BigDecimal(76), sideBets = BigDecimal(5), totalCash = BigDecimal(81)),
                    money("DEE", subtotal = BigDecimal(4), sideBets = BigDecimal(-10), totalCash = BigDecimal(-6)),
                    money("BOB", subtotal = BigDecimal(-50), sideBets = BigDecimal(20), totalCash = BigDecimal(-30)),
                    money("CAL", subtotal = BigDecimal(-30), sideBets = BigDecimal(-15), totalCash = BigDecimal(-45)),
                )
            owners.map { Triple(it.ownerName, it.seasonsPlayed, it.titles) } shouldContainExactly
                listOf(Triple("ANN", 2, 1), Triple("DEE", 1, 0), Triple("BOB", 2, 1), Triple("CAL", 1, 0))
        }
    }

    test("the champion is the team with the most total cash, side bets included") {
        apiTest(seededWith(season2025())) { client ->
            client.history().seasons.map { it.champions() } shouldContainExactly listOf(listOf("2025 BOB 2"))
        }
    }

    test("a season with no completed tournaments is left out of the seasons and the all-time table") {
        val unplayed =
            SeededSeason(
                year = 2027,
                entrants = listOf(Entrant("ANN"), Entrant("EVE")),
                statuses = listOf(TournamentStatus.Upcoming),
            )
        val unscheduled = SeededSeason(year = 2028, entrants = listOf(Entrant("EVE")), statuses = emptyList())
        val played = season2025()

        apiTest(seededWith(played, unplayed, unscheduled)) { client ->
            val history = client.history()

            history.seasons.map { it.seasonId } shouldContainExactly listOf(played.season.id)
            history.owners.map { it.ownerName to it.seasonsPlayed } shouldContainExactly
                listOf("BOB" to 1, "ANN" to 1, "CAL" to 1)
        }
    }

    listOf(TournamentStatus.InProgress, TournamentStatus.Upcoming).forEach { remaining ->
        test("a season with an event still ${remaining.value} is left out, since its leader is no champion yet") {
            val underway =
                SeededSeason(
                    year = 2026,
                    entrants = listOf(Entrant("ANN", winnings = 18), Entrant("BOB")),
                    statuses = listOf(TournamentStatus.Completed, remaining),
                )

            apiTest(seededWith(underway)) { client ->
                client.history() shouldBe LeagueHistory(seasons = emptyList(), owners = emptyList())
            }
        }
    }

    test("teams tied for first share the title, and each owner is credited with one") {
        val tied =
            SeededSeason(
                year = 2025,
                entrants = listOf(Entrant("ANN", winnings = 18), Entrant("BOB", winnings = 18), Entrant("CAL")),
            )

        apiTest(seededWith(tied)) { client ->
            val history = client.history()

            history.seasons.map { it.champions() } shouldContainExactly listOf(listOf("2025 ANN 1", "2025 BOB 2"))
            history.owners.map { it.ownerName to it.titles } shouldContainExactly
                listOf("ANN" to 1, "BOB" to 1, "CAL" to 0)
        }
    }

    test("a season nobody won money in has standings but no champion") {
        val scoreless = SeededSeason(year = 2025, entrants = listOf(Entrant("ANN"), Entrant("BOB")))

        apiTest(seededWith(scoreless)) { client ->
            val history = client.history()

            history.seasons.map { it.standings.size } shouldContainExactly listOf(2)
            history.seasons.flatMap { it.champions() }.shouldBeEmpty()
            history.owners.map { it.titles } shouldContainExactly listOf(0, 0)
        }
    }

    test("an owner with two teams in one season has both teams' money and one season played") {
        val doubled =
            SeededSeason(
                year = 2025,
                entrants = listOf(Entrant("ANN", winnings = 18), Entrant("ANN", winnings = 18), Entrant("BOB")),
            )

        apiTest(seededWith(doubled)) { client ->
            val owners = client.history().owners

            owners.map { money(it.ownerName, it.subtotal, it.sideBets, it.totalCash) } shouldContainExactly
                listOf(
                    money("ANN", subtotal = BigDecimal(36), sideBets = BigDecimal.ZERO, totalCash = BigDecimal(36)),
                    money("BOB", subtotal = BigDecimal(-36), sideBets = BigDecimal.ZERO, totalCash = BigDecimal(-36)),
                )
            owners.map { Triple(it.ownerName, it.seasonsPlayed, it.titles) } shouldContainExactly
                listOf(Triple("ANN", 1, 1), Triple("BOB", 1, 0))
        }
    }

    test("another league's seasons stay out of this league's history") {
        val elsewhere =
            SeededSeason(year = 2025, entrants = listOf(Entrant("ZOE", winnings = 18)), leagueId = OTHER_LEAGUE_ID)
        val played = season2025()

        apiTest(seededWith(played, elsewhere)) { client ->
            client.history().owners.map { it.ownerName } shouldContainExactly listOf("BOB", "ANN", "CAL")
            client.history(OTHER_LEAGUE_ID).owners.map { it.ownerName } shouldContainExactly listOf("ZOE")
        }
    }

    test("a league with no seasons has an empty history") {
        apiTest { client ->
            client.history() shouldBe LeagueHistory(seasons = emptyList(), owners = emptyList())
        }
    }

    test("a league id that is not a UUID is refused as a bad request") {
        apiTest { client ->
            client.get("/api/v1/leagues/not-a-uuid/history").status shouldBe HttpStatusCode.BadRequest
        }
    }
})
