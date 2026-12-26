package com.cwfgw.reports

import com.cwfgw.espn.EspnCompetitor
import com.cwfgw.espn.EspnStatus
import com.cwfgw.espn.EspnTournament
import com.cwfgw.espn.FakeEspnClient
import com.cwfgw.golfers.FakeGolferRepository
import com.cwfgw.golfers.Golfer
import com.cwfgw.golfers.GolferId
import com.cwfgw.leagues.LeagueId
import com.cwfgw.result.Result
import com.cwfgw.scoring.FakeScoringRepository
import com.cwfgw.scoring.FantasyScore
import com.cwfgw.scoring.FantasyScoreId
import com.cwfgw.seasons.CreateSeasonRequest
import com.cwfgw.seasons.FakeSeasonRepository
import com.cwfgw.seasons.SeasonId
import com.cwfgw.seasons.SeasonRules
import com.cwfgw.teams.FakeTeamRepository
import com.cwfgw.teams.RosterEntry
import com.cwfgw.teams.RosterEntryId
import com.cwfgw.teams.Team
import com.cwfgw.teams.TeamId
import com.cwfgw.testing.FakeTransactor
import com.cwfgw.testing.noopTransactionContext
import com.cwfgw.testing.orFail
import com.cwfgw.testing.testEspnService
import com.cwfgw.tournamentLinks.FakeTournamentLinkRepository
import com.cwfgw.tournaments.EventZone
import com.cwfgw.tournaments.FakeTournamentRepository
import com.cwfgw.tournaments.HoleScore
import com.cwfgw.tournaments.NewTournamentResult
import com.cwfgw.tournaments.RoundProgress
import com.cwfgw.tournaments.RoundScorecard
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentId
import com.cwfgw.tournaments.TournamentResult
import com.cwfgw.tournaments.TournamentResultId
import com.cwfgw.tournaments.TournamentStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private val LEAGUE_ID = LeagueId(UUID.fromString("00000000-0000-0000-0000-000000000111"))
private val SEASON_ID = SeasonId(UUID.fromString("00000000-0000-0000-0000-000000000aaa"))
private val MASTERS_ID = TournamentId(UUID.fromString("00000000-0000-0000-0000-000000000b01"))
private val SONY_ID = TournamentId(UUID.fromString("00000000-0000-0000-0000-000000000b02"))
private val TEAM_A = teamFixture("c01", "BROWN")
private val TEAM_B = teamFixture("c02", "WOMBLE")
private val TEAM_C = teamFixture("c03", "ALVAREZ")

private fun teamFixture(
    idHex: String,
    name: String,
): Team =
    Team(
        id = TeamId(UUID.fromString("00000000-0000-0000-0000-000000000$idHex")),
        seasonId = SEASON_ID,
        ownerName = "Owner $name",
        teamName = name,
        teamNumber = null,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
        updatedAt = Instant.parse("2026-01-01T00:00:00Z"),
    )

private fun golferFixture(
    idHex: String,
    firstName: String,
    lastName: String,
): Golfer =
    Golfer(
        id = GolferId(UUID.fromString("00000000-0000-0000-0000-000000000$idHex")),
        pgaPlayerId = "pga-$idHex",
        firstName = firstName,
        lastName = lastName,
        country = null,
        worldRanking = null,
        updatedAt = Instant.parse("2026-01-01T00:00:00Z"),
    )

private fun tournamentFixture(
    id: TournamentId,
    name: String,
    startDate: String,
    status: TournamentStatus = TournamentStatus.Completed,
    week: String? = null,
    isTeamEvent: Boolean = false,
): Tournament =
    Tournament(
        id = id,
        pgaTournamentId = null,
        name = name,
        seasonId = SEASON_ID,
        startDate = LocalDate.parse(startDate),
        endDate = LocalDate.parse(startDate).plusDays(3),
        courseName = null,
        status = status,
        purseAmount = null,
        payoutMultiplier = BigDecimal("1.0000"),
        week = week,
        isTeamEvent = isTeamEvent,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
    )

private fun rosterEntry(
    teamId: TeamId,
    golferId: GolferId,
    draftRound: Int,
    ownershipPct: BigDecimal = BigDecimal(100),
): RosterEntry =
    RosterEntry(
        id = RosterEntryId(UUID.randomUUID()),
        teamId = teamId,
        golferId = golferId,
        acquiredVia = "draft",
        draftRound = draftRound,
        ownershipPct = ownershipPct,
        acquiredAt = Instant.parse("2026-01-01T00:00:00Z"),
    )

private fun resultFixture(
    tournamentId: TournamentId,
    golferId: GolferId,
    position: Int?,
    scoreToPar: Int? = -5,
    totalStrokes: Int? = 270,
    rounds: List<Int> = emptyList(),
): TournamentResult =
    TournamentResult(
        id = TournamentResultId(UUID.randomUUID()),
        tournamentId = tournamentId,
        golferId = golferId,
        position = position,
        scoreToPar = scoreToPar,
        totalStrokes = totalStrokes,
        earnings = null,
        round1 = rounds.getOrNull(0),
        round2 = rounds.getOrNull(1),
        round3 = rounds.getOrNull(2),
        round4 = rounds.getOrNull(3),
        madeCut = position != null,
        pairKey = null,
    )

private fun scoreFixture(
    teamId: TeamId,
    tournamentId: TournamentId,
    golferId: GolferId,
    points: BigDecimal,
    position: Int,
    numTied: Int = 1,
): FantasyScore =
    FantasyScore(
        id = FantasyScoreId(UUID.randomUUID()),
        seasonId = SEASON_ID,
        teamId = teamId,
        tournamentId = tournamentId,
        golferId = golferId,
        points = points,
        position = position,
        numTied = numTied,
        basePayout = points,
        ownershipPct = BigDecimal(100),
        payout = points,
        multiplier = BigDecimal.ONE,
        calculatedAt = Instant.parse("2026-04-12T20:00:00Z"),
    )

private class Fixture(
    seedSeason: Boolean = true,
    initialTournaments: List<Tournament> = emptyList(),
    initialTeams: List<Team> = emptyList(),
    initialGolfers: List<Golfer> = emptyList(),
    initialRosters: List<RosterEntry> = emptyList(),
    initialResults: List<TournamentResult> = emptyList(),
    initialScores: List<FantasyScore> = emptyList(),
    espnByDate: Map<LocalDate, List<EspnTournament>> = emptyMap(),
    rules: SeasonRules? = null,
) {
    val seasonRepo: FakeSeasonRepository = FakeSeasonRepository(idFactory = { SEASON_ID })
    val tournamentRepo = FakeTournamentRepository(initial = initialTournaments)
    val teamRepo = FakeTeamRepository(initialTeams = initialTeams, initialRoster = initialRosters)
    val golferRepo = FakeGolferRepository(initial = initialGolfers)
    val scoringRepo = FakeScoringRepository(initialScores = initialScores)
    val espnClient = FakeEspnClient(tournamentsByDate = espnByDate)
    val service: WeeklyReportService

    init {
        if (seedSeason) {
            runBlocking {
                with(noopTransactionContext) {

                    seasonRepo.create(
                        CreateSeasonRequest(
                            leagueId = LEAGUE_ID,
                            name = "2026 Season",
                            seasonYear = 2026,
                            rules = rules,
                        ),
                    )
                }
            }
        }
        initialResults.forEach { result ->
            runBlocking {
                with(noopTransactionContext) {
                    tournamentRepo.upsertResult(result.tournamentId, asUpsertRequest(result))
                }
            }
        }
        val transactor = FakeTransactor()
        val linkRepo = FakeTournamentLinkRepository()
        val espnService =
            testEspnService(
                client = espnClient,
                seasonRepository = seasonRepo,
                golferRepository = golferRepo,
                teamRepository = teamRepo,
                tournamentRepository = tournamentRepo,
                linkRepository = linkRepo,
                tx = transactor,
            )
        service =
            WeeklyReportService(
                seasonRepository = seasonRepo,
                tournamentRepository = tournamentRepo,
                teamRepository = teamRepo,
                golferRepository = golferRepo,
                scoringRepository = scoringRepo,
                liveOverlayService = LiveOverlayService(espnService, requestFinalize = {}),
                tx = transactor,
            )
    }
}

private fun sideBetRules(
    amount: BigDecimal,
    rounds: List<Int>,
): SeasonRules = SeasonRules.defaults().copy(sideBetRounds = rounds, sideBetAmount = amount)

/** A completed Masters in which each team's pick in [round] has earned the amount paired with it. */
private fun sideBetFixture(
    rules: SeasonRules,
    round: Int,
    earnedByTeam: List<Pair<Team, BigDecimal>>,
): Fixture {
    val pickByTeam =
        earnedByTeam.mapIndexed { index, earned ->
            earned.first.id to golferFixture("e0$index", "Pick", "Pick$index")
        }.toMap()
    val scores =
        earnedByTeam.filter { (_, earned) -> earned.signum() > 0 }.map { (team, earned) ->
            scoreFixture(team.id, MASTERS_ID, pickByTeam.getValue(team.id).id, points = earned, position = 1)
        }
    return Fixture(
        rules = rules,
        initialTournaments = listOf(tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")),
        initialTeams = earnedByTeam.map { it.first },
        initialGolfers = pickByTeam.values.toList(),
        initialRosters = pickByTeam.map { (teamId, golfer) -> rosterEntry(teamId, golfer.id, draftRound = round) },
        initialScores = scores,
    )
}

/**
 * Round 2 staking 20, where ALVAREZ leads and WOMBLE ties BROWN behind it. Team numbers put WOMBLE first,
 * so a tie kept in team order differs from one broken by name.
 */
private fun wombleTiesBrownBehindAlvarez(): Fixture =
    sideBetFixture(
        rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(2)),
        round = 2,
        earnedByTeam =
            listOf(
                TEAM_B.copy(teamNumber = 1) to BigDecimal(4),
                TEAM_A.copy(teamNumber = 2) to BigDecimal(4),
                TEAM_C.copy(teamNumber = 3) to BigDecimal(10),
            ),
    )

private data class DraftPick(val team: Team, val round: Int, val golfer: Golfer)

/**
 * A completed Masters staking 20 on each of rounds 1 to 3, where every team holds a pick in every round.
 * BROWN breaks even in cash and in side bets, WOMBLE wins both and ALVAREZ loses both.
 */
private fun breakEvenWinnerAndLoser(): Fixture {
    val earnedByPick =
        mapOf(
            (TEAM_A to 1) to BigDecimal(6),
            (TEAM_B to 2) to BigDecimal(8),
            (TEAM_B to 3) to BigDecimal(4),
        )
    val picks =
        listOf(TEAM_A, TEAM_B, TEAM_C).flatMapIndexed { index, team ->
            (1..3).map { round -> DraftPick(team, round, golferFixture("f$index$round", "Pick", "Pick$index$round")) }
        }
    return Fixture(
        rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(1, 2, 3)),
        initialTournaments = listOf(tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")),
        initialTeams = listOf(TEAM_A, TEAM_B, TEAM_C),
        initialGolfers = picks.map { it.golfer },
        initialRosters = picks.map { rosterEntry(it.team.id, it.golfer.id, draftRound = it.round) },
        initialScores =
            picks.mapNotNull { pick ->
                earnedByPick[pick.team to pick.round]?.let { earned ->
                    scoreFixture(pick.team.id, MASTERS_ID, pick.golfer.id, points = earned, position = 1)
                }
            },
    )
}

/** An in-progress Masters on ESPN whose only competitor leads it. */
private fun liveMasters(leaderEspnId: String): EspnTournament =
    EspnTournament(
        espnId = "espn-masters",
        name = "The Masters",
        completed = false,
        competitors =
            listOf(
                EspnCompetitor(
                    espnId = leaderEspnId,
                    name = "Scottie Scheffler",
                    order = 1,
                    displayScore = "-12",
                    scoreToPar = -12,
                    totalStrokes = 270,
                    roundScores = listOf(68, 68, 67),
                    position = 1,
                    status = EspnStatus.Active,
                    isTeamPartner = false,
                    pairKey = null,
                ),
            ),
        isTeamEvent = false,
    )

/** A finalized Sony that paid BROWN's round-1 pick 18, then a Masters in play on ESPN that the same pick leads. */
private fun mastersInPlayAfterFinalizedSony(autoFinalize: Boolean = true): Fixture {
    val leader = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
    val mastersInProgress =
        tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", week = "15")
            .copy(
                status = TournamentStatus.InProgress,
                pgaTournamentId = "espn-masters",
                autoFinalize = autoFinalize,
            )
    return Fixture(
        initialTournaments =
            listOf(tournamentFixture(SONY_ID, "Sony Open", "2026-01-15", week = "2"), mastersInProgress),
        initialTeams = listOf(TEAM_A, TEAM_B),
        initialGolfers = listOf(leader),
        initialRosters = listOf(rosterEntry(TEAM_A.id, leader.id, draftRound = 1)),
        initialScores = listOf(scoreFixture(TEAM_A.id, SONY_ID, leader.id, BigDecimal(18), position = 1)),
        espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(liveMasters(leaderEspnId = "espn-p1"))),
    )
}

/** A completed Masters that pays WOMBLE's pick 18 and BROWN's 12, so the standings reverse the teams' own order. */
private fun mastersWonByTheLastTeamListed(): Fixture {
    val womblePick = golferFixture("301", "Scottie", "Scheffler")
    val brownPick = golferFixture("302", "Rory", "McIlroy")
    return Fixture(
        initialTournaments = listOf(tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")),
        initialTeams = listOf(TEAM_A, TEAM_B, TEAM_C),
        initialGolfers = listOf(womblePick, brownPick),
        initialRosters =
            listOf(
                rosterEntry(TEAM_B.id, womblePick.id, draftRound = 1),
                rosterEntry(TEAM_A.id, brownPick.id, draftRound = 1),
            ),
        initialScores =
            listOf(
                scoreFixture(TEAM_B.id, MASTERS_ID, womblePick.id, BigDecimal(18), position = 1),
                scoreFixture(TEAM_A.id, MASTERS_ID, brownPick.id, BigDecimal(12), position = 2),
            ),
    )
}

/**
 * A finalized Sony that paid BROWN 18, then a Masters in play whose top two on ESPN are both WOMBLE's,
 * enough to turn BROWN's lead into a loss once overlaid.
 */
private fun sonyLeadOvertakenLive(): Fixture {
    val brownPick = golferFixture("311", "Scottie", "Scheffler")
    val wombleLeader = golferFixture("312", "Rory", "McIlroy").copy(pgaPlayerId = "espn-p1")
    val wombleRunnerUp = golferFixture("313", "Xander", "Schauffele").copy(pgaPlayerId = "espn-p2")
    val mastersInProgress =
        tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", week = "15")
            .copy(status = TournamentStatus.InProgress, pgaTournamentId = "espn-masters")
    val liveField =
        EspnTournament(
            espnId = "espn-masters",
            name = "The Masters",
            completed = false,
            competitors =
                listOf(
                    espnRow(espnId = "espn-p1", name = "Rory McIlroy", position = 1),
                    espnRow(espnId = "espn-p2", name = "Xander Schauffele", position = 2),
                ),
            isTeamEvent = false,
        )
    return Fixture(
        initialTournaments =
            listOf(tournamentFixture(SONY_ID, "Sony Open", "2026-01-15", week = "2"), mastersInProgress),
        initialTeams = listOf(TEAM_A, TEAM_B),
        initialGolfers = listOf(brownPick, wombleLeader, wombleRunnerUp),
        initialRosters =
            listOf(
                rosterEntry(TEAM_A.id, brownPick.id, draftRound = 1),
                rosterEntry(TEAM_B.id, wombleLeader.id, draftRound = 1),
                rosterEntry(TEAM_B.id, wombleRunnerUp.id, draftRound = 2),
            ),
        initialScores = listOf(scoreFixture(TEAM_A.id, SONY_ID, brownPick.id, BigDecimal(18), position = 1)),
        espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(liveField)),
    )
}

/**
 * A completed Zurich in which [pairs] two-man teams share first place. BROWN and WOMBLE each roster one
 * partner of the first pair in round 1.
 */
private fun zurichWithPairsSharingFirst(pairs: Int): Fixture {
    val partners = (0 until pairs * 2).map { index -> golferFixture("a0$index", "Partner", "Partner$index") }
    val (brownPick, womblePick) = partners
    return Fixture(
        initialTournaments = listOf(tournamentFixture(MASTERS_ID, "Zurich Classic", "2026-04-23", isTeamEvent = true)),
        initialTeams = listOf(TEAM_A, TEAM_B),
        initialGolfers = partners,
        initialRosters =
            listOf(
                rosterEntry(TEAM_A.id, brownPick.id, draftRound = 1),
                rosterEntry(TEAM_B.id, womblePick.id, draftRound = 1),
            ),
        initialResults =
            partners.mapIndexed { index, partner ->
                resultFixture(MASTERS_ID, partner.id, position = 1).copy(pairKey = "team:${index / 2}")
            },
    )
}

private fun espnRow(
    espnId: String,
    name: String,
    position: Int,
    pairKey: String? = null,
): EspnCompetitor =
    EspnCompetitor(
        espnId = espnId,
        name = name,
        order = position,
        displayScore = "${position - 13}",
        scoreToPar = position - 13,
        totalStrokes = 203,
        roundScores = listOf(68, 68, 67),
        position = position,
        status = EspnStatus.Active,
        isTeamPartner = pairKey != null,
        pairKey = pairKey,
    )

/** As ESPN lists a field before its tee time: level par, no linescores, no strokes. */
private fun notTeedOffRow(
    espnId: String,
    name: String,
): EspnCompetitor =
    espnRow(espnId = espnId, name = name, position = 1)
        .copy(displayScore = "E", scoreToPar = 0, totalStrokes = null, roundScores = emptyList())

/** An in-progress Masters whose whole ESPN field is [field]; each of [picks] is a team's round-1 golfer. */
private fun liveFieldFixture(
    field: List<EspnCompetitor>,
    picks: List<Pair<Team, Golfer>>,
    autoFinalize: Boolean = true,
): Fixture {
    val inProgress =
        tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
            .copy(
                status = TournamentStatus.InProgress,
                pgaTournamentId = "espn-masters",
                autoFinalize = autoFinalize,
            )
    val event =
        EspnTournament(
            espnId = "espn-masters",
            name = "The Masters",
            completed = false,
            competitors = field,
            isTeamEvent = field.any { it.isTeamPartner },
        )
    return Fixture(
        initialTournaments = listOf(inProgress),
        initialTeams = listOf(TEAM_A, TEAM_B),
        initialGolfers = picks.map { (_, golfer) -> golfer },
        initialRosters = picks.map { (team, golfer) -> rosterEntry(team.id, golfer.id, draftRound = 1) },
        espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(event)),
    )
}

private suspend fun Fixture.roundOneCells(live: Boolean = false): List<ReportCell> =
    service.getReport(SEASON_ID, MASTERS_ID, live = live).orFail().teams.map { team ->
        team.cells.single { it.round == 1 }
    }

private suspend fun Fixture.mastersReport(): WeeklyReport =
    service.getReport(SEASON_ID, MASTERS_ID).orFail()

/** The opening score is what tells one competitor's card from another's. */
private fun cardWithOpeningScore(strokes: Int): List<RoundScorecard> =
    listOfNotNull(
        RoundScorecard.of(round = 1, played = listOf(HoleScore(hole = 1, par = 4, strokes = strokes))) { 4 },
    )

private fun Fixture.storeScorecards(
    golfer: Golfer,
    scorecards: List<RoundScorecard>,
    pairKey: String? = null,
) {
    with(noopTransactionContext) {
        tournamentRepo.upsertResult(
            MASTERS_ID,
            NewTournamentResult(golferId = golfer.id, position = 1, scorecards = scorecards, pairKey = pairKey),
        )
    }
}

/** What opening each leaderboard row shows, by its first player; null for a row with no card to open. */
private suspend fun Fixture.cardsByRow(live: Boolean): Map<String, List<RoundScorecard>?> =
    service.getReport(SEASON_ID, MASTERS_ID, live = live).orFail().liveLeaderboard.associate { row ->
        row.players.first().name to
            row.scorecardKey?.let { service.getScorecards(SEASON_ID, MASTERS_ID, it, live = live).orFail() }
    }

private fun asUpsertRequest(r: TournamentResult): NewTournamentResult =
    NewTournamentResult(
        golferId = r.golferId,
        position = r.position,
        scoreToPar = r.scoreToPar,
        totalStrokes = r.totalStrokes,
        earnings = r.earnings,
        round1 = r.round1,
        round2 = r.round2,
        round3 = r.round3,
        round4 = r.round4,
        madeCut = r.madeCut,
        pairKey = r.pairKey,
    )

@Suppress("LargeClass")
class WeeklyReportServiceSpec : FunSpec({

    test("getReport returns SeasonNotFound when the season id doesn't exist") {
        val fixture = Fixture(seedSeason = false)
        fixture.service.getReport(SEASON_ID, MASTERS_ID) shouldBe
            Result.Err(ReportError.SeasonNotFound(SEASON_ID))
    }

    test("getReport returns TournamentNotFound when the tournament id doesn't exist") {
        val fixture = Fixture()
        fixture.service.getReport(SEASON_ID, MASTERS_ID) shouldBe
            Result.Err(ReportError.TournamentNotFound(MASTERS_ID))
    }

    test("getReport with no rosters or scores produces 8 empty cells per team and zero totals") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()

        report.tournament.name shouldBe "The Masters"
        report.teams shouldHaveSize 2
        report.teams.forAll { col ->
            col.cells shouldHaveSize 8
            col.cells.forAll { cell ->
                cell.golferName shouldBe null
                cell.golferId shouldBe null
                cell.earnings.compareTo(BigDecimal.ZERO) shouldBe 0
            }
            col.weeklyTotal.compareTo(BigDecimal.ZERO) shouldBe 0
            col.totalCash.compareTo(BigDecimal.ZERO) shouldBe 0
        }
    }

    test("getReport surfaces single-tournament earnings and weekly +/- sums to zero across teams") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val miss = golferFixture("d02", "Rando", "Player")
        // Team A drafted the winner in round 1, Team B drafted a non-cash finisher.
        val rosters =
            listOf(
                rosterEntry(TEAM_A.id, winner.id, draftRound = 1),
                rosterEntry(TEAM_B.id, miss.id, draftRound = 1),
            )
        val results =
            listOf(
                resultFixture(MASTERS_ID, winner.id, position = 1),
                resultFixture(MASTERS_ID, miss.id, position = 11, scoreToPar = 5),
            )
        val winnerScore = scoreFixture(TEAM_A.id, MASTERS_ID, winner.id, points = BigDecimal(18), position = 1)
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner, miss),
                initialRosters = rosters,
                initialResults = results,
                initialScores = listOf(winnerScore),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()
        val a = report.teams.single { it.teamId == TEAM_A.id }
        val b = report.teams.single { it.teamId == TEAM_B.id }

        a.topTenEarnings.compareTo(BigDecimal(18)) shouldBe 0
        a.weeklyTotal.compareTo(BigDecimal(18)) shouldBe 0
        b.weeklyTotal.compareTo(BigDecimal(-18)) shouldBe 0
        a.weeklyTotal.add(b.weeklyTotal).compareTo(BigDecimal.ZERO) shouldBe 0
    }

    test("getReport standings rank teams by totalCash descending with sequential 1..N ranks") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val miss = golferFixture("d02", "Rando", "Player")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner, miss),
                initialRosters =
                    listOf(
                        rosterEntry(TEAM_A.id, winner.id, draftRound = 1),
                        rosterEntry(TEAM_B.id, miss.id, draftRound = 1),
                    ),
                initialResults =
                    listOf(
                        resultFixture(MASTERS_ID, winner.id, position = 1),
                        resultFixture(MASTERS_ID, miss.id, position = 11, scoreToPar = 5),
                    ),
                initialScores =
                    listOf(scoreFixture(TEAM_A.id, MASTERS_ID, winner.id, BigDecimal(18), position = 1)),
            )

        val standings = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail().standingsOrder

        standings.map { it.rank } shouldContainExactly listOf(1, 2)
        standings.first().teamName shouldBe TEAM_A.teamName
    }

    test("getReport surfaces top-10 finishers that no team rostered in undraftedTopTens") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val rostered = golferFixture("d01", "Scottie", "Scheffler")
        val undrafted = golferFixture("d02", "Rory", "McIlroy")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(rostered, undrafted),
                initialRosters = listOf(rosterEntry(TEAM_A.id, rostered.id, draftRound = 1)),
                initialResults =
                    listOf(
                        resultFixture(MASTERS_ID, rostered.id, position = 1),
                        resultFixture(MASTERS_ID, undrafted.id, position = 5),
                    ),
            )

        val undraftedFinishers = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail().undraftedTopTens

        undraftedFinishers shouldHaveSize 1
        undraftedFinishers.single().name shouldBe "R. McIlroy"
    }

    test("getReport renders a tied position with a 'T' prefix on every cell that shares it") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val a = golferFixture("d01", "Scottie", "Scheffler")
        val b = golferFixture("d02", "Rory", "McIlroy")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(a, b),
                initialRosters =
                    listOf(
                        rosterEntry(TEAM_A.id, a.id, draftRound = 1),
                        rosterEntry(TEAM_B.id, b.id, draftRound = 1),
                    ),
                initialResults =
                    listOf(
                        resultFixture(MASTERS_ID, a.id, position = 1),
                        resultFixture(MASTERS_ID, b.id, position = 1),
                    ),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()
        val teamA = report.teams.single { it.teamId == TEAM_A.id }
        val teamB = report.teams.single { it.teamId == TEAM_B.id }
        teamA.cells.first { it.round == 1 }.positionLabel shouldBe "T1"
        teamB.cells.first { it.round == 1 }.positionLabel shouldBe "T1"
        teamA.cells.first { it.round == 1 }.finish shouldBe ReportCellFinish(position = 1, tied = true)
    }

    test("getReport leaves a team event's pair untied when it has its position to itself") {
        val cells = zurichWithPairsSharingFirst(pairs = 1).roundOneCells()

        cells.map { it.finish } shouldContainExactly List(2) { ReportCellFinish(position = 1, tied = false) }
        cells.map { it.positionLabel } shouldContainExactly listOf("1", "1")
    }

    test("getReport marks a team event's pair tied when a second pair shares its position") {
        val cells = zurichWithPairsSharingFirst(pairs = 2).roundOneCells()

        cells.map { it.finish } shouldContainExactly List(2) { ReportCellFinish(position = 1, tied = true) }
        cells.map { it.positionLabel } shouldContainExactly listOf("T1", "T1")
    }

    test("getReport sideBetDetail emits one row per configured side-bet round (default 5,6,7,8)") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()

        report.sideBetDetail.map { it.round } shouldContainExactly listOf(5, 6, 7, 8)
        report.sideBetDetail.forAll { round ->
            round.teams shouldHaveSize 2
            round.teams.forAll { entry -> entry.payout.compareTo(BigDecimal.ZERO) shouldBe 0 }
        }
    }

    test("getReport carries the season's own side-bet amount and rounds in place of the defaults") {
        val fixture =
            sideBetFixture(
                rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(2, 3)),
                round = 2,
                earnedByTeam = listOf(TEAM_A to BigDecimal(12), TEAM_B to BigDecimal(4)),
            )

        val report = fixture.mastersReport()

        report.sideBetRules shouldBe ReportSideBetRules(amountPerTeam = BigDecimal("20.0000"), rounds = listOf(2, 3))
        report.sideBetDetail.map { it.round } shouldContainExactly listOf(2, 3)
        val secondRound = report.sideBetDetail.first().teams
        secondRound.map { it.teamName } shouldContainExactly listOf("BROWN", "WOMBLE")
        secondRound.map { it.payout.toPlainString() } shouldContainExactly listOf("20.0000", "-20.0000")
        secondRound.map { it.outcome } shouldContainExactly listOf(SideBetOutcome.Won, SideBetOutcome.Lost)
    }

    test("getSeasonReport carries the season's own side-bet amount and rounds in place of the defaults") {
        val fixture =
            sideBetFixture(
                rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(2, 3)),
                round = 3,
                earnedByTeam = listOf(TEAM_A to BigDecimal(4), TEAM_B to BigDecimal(12)),
            )

        val report = fixture.service.getSeasonReport(SEASON_ID).orFail()

        report.sideBetRules shouldBe ReportSideBetRules(amountPerTeam = BigDecimal("20.0000"), rounds = listOf(2, 3))
        report.sideBetDetail.map { it.round } shouldContainExactly listOf(2, 3)
        val thirdRound = report.sideBetDetail.last().teams
        thirdRound.map { it.teamName } shouldContainExactly listOf("WOMBLE", "BROWN")
        thirdRound.map { it.payout.toPlainString() } shouldContainExactly listOf("20.0000", "-20.0000")
        thirdRound.map { it.outcome } shouldContainExactly listOf(SideBetOutcome.Won, SideBetOutcome.Lost)
    }

    test("a tied side-bet round marks every tied team a winner and no other") {
        val fixture =
            sideBetFixture(
                rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(2)),
                round = 2,
                earnedByTeam = listOf(TEAM_A to BigDecimal(10), TEAM_B to BigDecimal(4), TEAM_C to BigDecimal(10)),
            )

        val tiedRound = fixture.mastersReport().sideBetDetail.single().teams

        tiedRound.associate { it.teamName to it.outcome } shouldBe
            mapOf("BROWN" to SideBetOutcome.Won, "WOMBLE" to SideBetOutcome.Lost, "ALVAREZ" to SideBetOutcome.Won)
        tiedRound.associate { it.teamName to it.payout.toPlainString() } shouldBe
            mapOf("BROWN" to "10.0000", "WOMBLE" to "-20.0000", "ALVAREZ" to "10.0000")
    }

    test("getReport ranks each side-bet round best cumulative first, a tie keeping the report's team order") {
        val report = wombleTiesBrownBehindAlvarez().mastersReport()

        report.teams.map { it.teamName } shouldContainExactly listOf("WOMBLE", "BROWN", "ALVAREZ")
        report.sideBetDetail.single().teams.map { it.teamName } shouldContainExactly
            listOf("ALVAREZ", "WOMBLE", "BROWN")
    }

    test("getReport ranks side-bet standings best side-bet total first, a tie keeping the report's team order") {
        val report = wombleTiesBrownBehindAlvarez().mastersReport()
        val nameById = report.teams.associate { it.teamId to it.teamName }

        report.sideBetStandings.map(nameById::getValue) shouldContainExactly listOf("ALVAREZ", "WOMBLE", "BROWN")
        report.teams.map { it.sideBets.toPlainString() } shouldContainExactly listOf("-20.0000", "-20.0000", "40.0000")
    }

    test("a side-bet round every team ties is won by all of them even though nobody is paid") {
        val fixture =
            sideBetFixture(
                rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(2)),
                round = 2,
                earnedByTeam = listOf(TEAM_A to BigDecimal(10), TEAM_B to BigDecimal(10)),
            )

        val tiedRound = fixture.mastersReport().sideBetDetail.single().teams

        tiedRound.map { it.outcome } shouldContainExactly listOf(SideBetOutcome.Won, SideBetOutcome.Won)
        tiedRound.forAll { it.payout.compareTo(BigDecimal.ZERO) shouldBe 0 }
    }

    test("a side-bet round nobody has earned in yet settles no outcome for any team") {
        val fixture =
            sideBetFixture(
                rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(2)),
                round = 2,
                earnedByTeam = listOf(TEAM_A to BigDecimal.ZERO, TEAM_B to BigDecimal.ZERO),
            )

        val openRound = fixture.mastersReport().sideBetDetail.single().teams

        openRound.map { it.outcome } shouldContainExactly listOf(null, null)
    }

    test("a season that stakes nothing on side bets reports no rules and no side-bet rounds") {
        val stakingNothing =
            listOf(
                sideBetRules(amount = BigDecimal.ZERO, rounds = listOf(2, 3)),
                sideBetRules(amount = BigDecimal("0.00"), rounds = listOf(2, 3)),
            )

        stakingNothing.forAll { rules ->
            val fixture =
                sideBetFixture(
                    rules = rules,
                    round = 2,
                    earnedByTeam = listOf(TEAM_A to BigDecimal(12), TEAM_B to BigDecimal(4)),
                )

            val report = fixture.mastersReport()

            report.sideBetRules shouldBe null
            report.sideBetDetail.shouldBeEmpty()
            report.teams.forAll { it.sideBets.compareTo(BigDecimal.ZERO) shouldBe 0 }
        }
    }

    test("a season with no side-bet rounds reports no rules and settles no side bets, whatever its amount") {
        val fixture =
            sideBetFixture(
                rules = sideBetRules(amount = BigDecimal(20), rounds = emptyList()),
                round = 2,
                earnedByTeam = listOf(TEAM_A to BigDecimal(12), TEAM_B to BigDecimal(4)),
            )

        val report = fixture.mastersReport()

        report.sideBetRules shouldBe null
        report.sideBetDetail.shouldBeEmpty()
        report.teams.forAll { it.sideBets.compareTo(BigDecimal.ZERO) shouldBe 0 }
    }

    test("getReport totals what its teams won and lost, in cash and in side bets") {
        val report = breakEvenWinnerAndLoser().mastersReport()

        report.teams.associate { it.teamName to it.totalCash.toInt() } shouldBe
            mapOf("BROWN" to 0, "WOMBLE" to 78, "ALVAREZ" to -78)
        report.cashTotals.won.compareTo(BigDecimal(78)) shouldBe 0
        report.cashTotals.lost.compareTo(BigDecimal(-78)) shouldBe 0
        report.cashTotals.net.compareTo(BigDecimal.ZERO) shouldBe 0
        report.teams.associate { it.teamName to it.sideBets.toInt() } shouldBe
            mapOf("BROWN" to 0, "WOMBLE" to 60, "ALVAREZ" to -60)
        report.sideBetTotals.won.compareTo(BigDecimal(60)) shouldBe 0
        report.sideBetTotals.lost.compareTo(BigDecimal(-60)) shouldBe 0
        report.sideBetTotals.net.compareTo(BigDecimal.ZERO) shouldBe 0
    }

    test("getSeasonReport totals what its teams won and lost, in cash and in side bets") {
        val report = breakEvenWinnerAndLoser().service.getSeasonReport(SEASON_ID).orFail()

        report.teams.associate { it.teamName to it.totalCash.toInt() } shouldBe
            mapOf("BROWN" to 0, "WOMBLE" to 78, "ALVAREZ" to -78)
        report.cashTotals.won.compareTo(BigDecimal(78)) shouldBe 0
        report.cashTotals.lost.compareTo(BigDecimal(-78)) shouldBe 0
        report.cashTotals.net.compareTo(BigDecimal.ZERO) shouldBe 0
        report.teams.associate { it.teamName to it.sideBets.toInt() } shouldBe
            mapOf("BROWN" to 0, "WOMBLE" to 60, "ALVAREZ" to -60)
        report.sideBetTotals.won.compareTo(BigDecimal(60)) shouldBe 0
        report.sideBetTotals.lost.compareTo(BigDecimal(-60)) shouldBe 0
        report.sideBetTotals.net.compareTo(BigDecimal.ZERO) shouldBe 0
    }

    test("getReport with live=true keeps the season's side-bet rules and settles outcomes on the live projection") {
        val leader = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val trailer = golferFixture("202", "Rando", "Player")
        val mastersInProgress =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
                .copy(status = TournamentStatus.InProgress, pgaTournamentId = "espn-masters")
        val fixture =
            Fixture(
                rules = sideBetRules(amount = BigDecimal(20), rounds = listOf(1)),
                initialTournaments = listOf(mastersInProgress),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(leader, trailer),
                initialRosters =
                    listOf(
                        rosterEntry(TEAM_A.id, leader.id, draftRound = 1),
                        rosterEntry(TEAM_B.id, trailer.id, draftRound = 1),
                    ),
                espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(liveMasters(leaderEspnId = "espn-p1"))),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()

        report.live shouldBe true
        report.sideBetRules shouldBe ReportSideBetRules(amountPerTeam = BigDecimal("20.0000"), rounds = listOf(1))
        val firstRound = report.sideBetDetail.single().teams
        firstRound.map { it.teamName to it.outcome } shouldContainExactly
            listOf("BROWN" to SideBetOutcome.Won, "WOMBLE" to SideBetOutcome.Lost)
        firstRound.map { it.payout.toPlainString() } shouldContainExactly listOf("20.0000", "-20.0000")
    }

    test("sideBetDetail does not double-apply ownership for partial-share picks") {
        // Two teams split a single golfer 50/50 in the R5 side-bet round. The
        // golfer scored a $20 base payout this week, so each team's persisted
        // FantasyScore.points is already $10 (basePayout * 0.5). The side-bet
        // cumulative for each team should be $10
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val shared = golferFixture("d01", "Scottie", "Scheffler")
        val rosters =
            listOf(
                rosterEntry(TEAM_A.id, shared.id, draftRound = 5, ownershipPct = BigDecimal(50)),
                rosterEntry(TEAM_B.id, shared.id, draftRound = 5, ownershipPct = BigDecimal(50)),
            )
        val scores =
            listOf(
                scoreFixture(TEAM_A.id, MASTERS_ID, shared.id, points = BigDecimal(10), position = 1),
                scoreFixture(TEAM_B.id, MASTERS_ID, shared.id, points = BigDecimal(10), position = 1),
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(shared),
                initialRosters = rosters,
                initialResults = listOf(resultFixture(MASTERS_ID, shared.id, position = 1)),
                initialScores = scores,
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()

        val r5 = report.sideBetDetail.single { it.round == 5 }
        r5.teams.single { it.teamId == TEAM_A.id }.cumulativeEarnings.compareTo(BigDecimal(10)) shouldBe 0
        r5.teams.single { it.teamId == TEAM_B.id }.cumulativeEarnings.compareTo(BigDecimal(10)) shouldBe 0
    }

    test("getReport's `previous` field accumulates weekly +/- from prior completed tournaments") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val miss = golferFixture("d02", "Rando", "Player")
        val rosters =
            listOf(
                rosterEntry(TEAM_A.id, winner.id, draftRound = 1),
                rosterEntry(TEAM_B.id, miss.id, draftRound = 1),
            )
        // Prior tournament (Sony): Team A's golfer wins.
        val priorWinnerScore = scoreFixture(TEAM_A.id, SONY_ID, winner.id, BigDecimal(18), position = 1)
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner, miss),
                initialRosters = rosters,
                initialResults =
                    listOf(
                        resultFixture(SONY_ID, winner.id, position = 1),
                        resultFixture(MASTERS_ID, miss.id, position = 11, scoreToPar = 5),
                    ),
                initialScores = listOf(priorWinnerScore),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()
        val a = report.teams.single { it.teamId == TEAM_A.id }
        val b = report.teams.single { it.teamId == TEAM_B.id }

        // Sony's zero-sum split: A earned $18, total pot $18, N=2 → A's prior = $18×2 - $18 = $18; B's = -$18.
        a.previous.compareTo(BigDecimal(18)) shouldBe 0
        b.previous.compareTo(BigDecimal(-18)) shouldBe 0
        // Sanity: Masters has no rostered scoring so weekly is 0; subtotal = previous.
        a.weeklyTotal.compareTo(BigDecimal.ZERO) shouldBe 0
        a.subtotal.compareTo(BigDecimal(18)) shouldBe 0
    }

    test("getReport renders the picked golfer's last name in upper case") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val scottie = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A),
                initialGolfers = listOf(scottie),
                initialRosters = listOf(rosterEntry(TEAM_A.id, scottie.id, draftRound = 1)),
            )

        val cell =
            fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()
                .teams.single().cells.first { it.round == 1 }
        cell.golferName shouldBe "SCHEFFLER"
    }

    test("getReport with an empty teams list returns an empty grid plus zero-payout side-bet detail rows") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val fixture = Fixture(initialTournaments = listOf(masters))

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()

        report.teams.shouldBeEmpty()
        report.standingsOrder.shouldBeEmpty()
        report.undraftedTopTens.shouldBeEmpty()
        report.sideBetDetail.map { it.round } shouldContainExactly listOf(5, 6, 7, 8)
        report.sideBetDetail.forAll { it.teams.shouldBeEmpty() }
    }

    // ========== getSeasonReport ==========

    test("getSeasonReport returns SeasonNotFound when the season id doesn't exist") {
        val fixture = Fixture(seedSeason = false)
        fixture.service.getSeasonReport(SEASON_ID) shouldBe Result.Err(ReportError.SeasonNotFound(SEASON_ID))
    }

    test("getSeasonReport with no completed tournaments produces empty cells and zero totals") {
        val fixture = Fixture(initialTeams = listOf(TEAM_A, TEAM_B))

        val report = fixture.service.getSeasonReport(SEASON_ID).orFail()

        report.tournament.name shouldBe "All Tournaments"
        report.teams.forAll { col ->
            col.weeklyTotal.compareTo(BigDecimal.ZERO) shouldBe 0
            col.subtotal.compareTo(BigDecimal.ZERO) shouldBe 0
        }
    }

    test("getSeasonReport rolls earnings up across multiple tournaments per team") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val miss = golferFixture("d02", "Rando", "Player")
        val rosters =
            listOf(
                rosterEntry(TEAM_A.id, winner.id, draftRound = 1),
                rosterEntry(TEAM_B.id, miss.id, draftRound = 1),
            )
        val results =
            listOf(
                resultFixture(SONY_ID, winner.id, position = 1),
                resultFixture(MASTERS_ID, winner.id, position = 1),
                resultFixture(MASTERS_ID, miss.id, position = 11, scoreToPar = 5),
            )
        val scores =
            listOf(
                scoreFixture(TEAM_A.id, SONY_ID, winner.id, BigDecimal(18), position = 1),
                scoreFixture(TEAM_A.id, MASTERS_ID, winner.id, BigDecimal(18), position = 1),
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner, miss),
                initialRosters = rosters,
                initialResults = results,
                initialScores = scores,
            )

        val report = fixture.service.getSeasonReport(SEASON_ID).orFail()
        val a = report.teams.single { it.teamId == TEAM_A.id }
        val b = report.teams.single { it.teamId == TEAM_B.id }

        // A earned $18 in Sony + $18 in Masters = $36; B never earned.
        // Per-tournament weekly: A = +$18, B = -$18; over 2 tournaments: A = +$36, B = -$36.
        a.topTenEarnings.compareTo(BigDecimal(36)) shouldBe 0
        a.weeklyTotal.compareTo(BigDecimal(36)) shouldBe 0
        b.weeklyTotal.compareTo(BigDecimal(-36)) shouldBe 0
        a.topTenCount shouldBe 2
        a.cells.first { it.round == 1 }.positionLabel shouldBe "2x"
        a.cells.first { it.round == 1 }.finish shouldBe null
    }

    test("getSeasonReport's undraftedTopTens aggregates a golfer's payouts across tournaments") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val undrafted = golferFixture("d02", "Rory", "McIlroy")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A),
                initialGolfers = listOf(undrafted),
                initialResults =
                    listOf(
                        resultFixture(SONY_ID, undrafted.id, position = 1),
                        resultFixture(MASTERS_ID, undrafted.id, position = 5),
                    ),
            )

        val undraftedFinishers = fixture.service.getSeasonReport(SEASON_ID).orFail().undraftedTopTens

        undraftedFinishers shouldHaveSize 1
        undraftedFinishers.single().name shouldBe "R. McIlroy"
        // Sony pos 1 = $18, Masters pos 5 = $7 → $25 total
        undraftedFinishers.single().payout.compareTo(BigDecimal(25)) shouldBe 0
    }

    // ========== getRankings ==========

    test("getRankings returns SeasonNotFound when the season id doesn't exist") {
        val fixture = Fixture(seedSeason = false)
        fixture.service.getRankings(SEASON_ID) shouldBe Result.Err(ReportError.SeasonNotFound(SEASON_ID))
    }

    test("getRankings returns TournamentNotFound when the cutoff tournament id doesn't exist") {
        val fixture = Fixture()
        val ghost = TournamentId(UUID.fromString("00000000-0000-0000-0000-000000000fff"))
        fixture.service.getRankings(SEASON_ID, throughTournamentId = ghost) shouldBe
            Result.Err(ReportError.TournamentNotFound(ghost))
    }

    test("getRankings produces one series entry per included tournament with cumulative totals") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15", week = "2")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", week = "15")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val rosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1))
        val scores =
            listOf(
                scoreFixture(TEAM_A.id, SONY_ID, winner.id, BigDecimal(18), position = 1),
                scoreFixture(TEAM_A.id, MASTERS_ID, winner.id, BigDecimal(18), position = 1),
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = rosters,
                initialScores = scores,
            )

        val rankings = fixture.service.getRankings(SEASON_ID).orFail()

        rankings.weeks shouldContainExactly listOf("2", "15")
        rankings.tournamentNames shouldContainExactly listOf("Sony Open", "The Masters")
        rankings.teams.first().teamName shouldBe TEAM_A.teamName
        // Series after Sony = +$18, after Masters = +$36.
        // Team A is the leader; +$18 each tournament (zero-sum vs. the one other team).
        val a = rankings.teams.single { it.teamId == TEAM_A.id }
        a.subtotal.compareTo(BigDecimal(36)) shouldBe 0
        a.series.map { it.compareTo(BigDecimal(0)) } shouldContainExactly listOf(1, 1)
        a.series.getOrNull(0).shouldNotBeNull().compareTo(BigDecimal(18)) shouldBe 0
        a.series.getOrNull(1).shouldNotBeNull().compareTo(BigDecimal(36)) shouldBe 0
    }

    test("getRankings respects the through cutoff and excludes later tournaments") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1)),
                initialScores =
                    listOf(
                        scoreFixture(TEAM_A.id, SONY_ID, winner.id, BigDecimal(18), position = 1),
                        scoreFixture(TEAM_A.id, MASTERS_ID, winner.id, BigDecimal(18), position = 1),
                    ),
            )

        val rankings = fixture.service.getRankings(SEASON_ID, throughTournamentId = SONY_ID).orFail()

        rankings.tournamentNames shouldContainExactly listOf("Sony Open")
        rankings.teams.single { it.teamId == TEAM_A.id }.subtotal.compareTo(BigDecimal(18)) shouldBe 0
    }

    test("getRankings orders teams by totalCash descending, not by the order the season lists them") {
        val rankings = mastersWonByTheLastTeamListed().service.getRankings(SEASON_ID).orFail()

        rankings.teams.map { it.teamName } shouldContainExactly
            listOf(TEAM_B.teamName, TEAM_A.teamName, TEAM_C.teamName)
        rankings.teams.map { it.totalCash.toInt() } shouldContainExactly listOf(24, 6, -30)
    }

    test("getRankings totals its teams' totalCash into won, lost and net") {
        val rankings = mastersWonByTheLastTeamListed().service.getRankings(SEASON_ID).orFail()

        rankings.cashTotals.won.compareTo(BigDecimal(30)) shouldBe 0
        rankings.cashTotals.lost.compareTo(BigDecimal(-30)) shouldBe 0
        rankings.cashTotals.net.signum() shouldBe 0
    }

    test("getRankings with live=true orders teams by their overlaid totalCash") {
        val fixture = sonyLeadOvertakenLive()

        val finalized = fixture.service.getRankings(SEASON_ID, throughTournamentId = MASTERS_ID).orFail()
        val overlaid = fixture.service.getRankings(SEASON_ID, throughTournamentId = MASTERS_ID, live = true).orFail()

        finalized.teams.map { it.teamName } shouldContainExactly listOf(TEAM_A.teamName, TEAM_B.teamName)
        overlaid.teams.map { it.teamName } shouldContainExactly listOf(TEAM_B.teamName, TEAM_A.teamName)
        overlaid.teams.map { it.totalCash.toInt() } shouldContainExactly listOf(12, -12)
    }

    test("getRankings with live=true totals the overlaid totalCash, not the finalized") {
        val fixture = sonyLeadOvertakenLive()

        val finalized = fixture.service.getRankings(SEASON_ID, throughTournamentId = MASTERS_ID).orFail()
        val overlaid = fixture.service.getRankings(SEASON_ID, throughTournamentId = MASTERS_ID, live = true).orFail()

        finalized.cashTotals.won.compareTo(BigDecimal(18)) shouldBe 0
        finalized.cashTotals.lost.compareTo(BigDecimal(-18)) shouldBe 0
        overlaid.live shouldBe true
        overlaid.cashTotals.won.compareTo(BigDecimal(12)) shouldBe 0
        overlaid.cashTotals.lost.compareTo(BigDecimal(-12)) shouldBe 0
        overlaid.cashTotals.net.signum() shouldBe 0
    }

    // ========== getGolferHistory ==========

    test("getGolferHistory returns SeasonNotFound when the season id doesn't exist") {
        val fixture = Fixture(seedSeason = false)
        val golferId = GolferId(UUID.fromString("00000000-0000-0000-0000-000000000d01"))
        fixture.service.getGolferHistory(SEASON_ID, golferId) shouldBe
            Result.Err(ReportError.SeasonNotFound(SEASON_ID))
    }

    test("getGolferHistory returns GolferNotFound when the golfer id doesn't exist") {
        val ghost = GolferId(UUID.fromString("00000000-0000-0000-0000-000000000999"))
        val fixture = Fixture()
        fixture.service.getGolferHistory(SEASON_ID, ghost) shouldBe Result.Err(ReportError.GolferNotFound(ghost))
    }

    test("getGolferHistory returns an empty results list and zero totals for a golfer with no top-10 finishes") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val golfer = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony),
                initialGolfers = listOf(golfer),
                initialResults = listOf(resultFixture(SONY_ID, golfer.id, position = 25, scoreToPar = 5)),
            )

        val history = fixture.service.getGolferHistory(SEASON_ID, golfer.id).orFail()

        history.golferName shouldBe "Scottie Scheffler"
        history.results.shouldBeEmpty()
        history.topTens shouldBe 0
        history.totalEarnings.compareTo(BigDecimal.ZERO) shouldBe 0
    }

    test("getGolferHistory lists each top-10 finish with its position and tieSplitPayout") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val golfer = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialGolfers = listOf(golfer),
                initialResults =
                    listOf(
                        resultFixture(SONY_ID, golfer.id, position = 1),
                        resultFixture(MASTERS_ID, golfer.id, position = 5),
                    ),
            )

        val history = fixture.service.getGolferHistory(SEASON_ID, golfer.id).orFail()

        history.topTens shouldBe 2
        history.results.map { it.tournament } shouldContainExactly listOf("Sony Open", "The Masters")
        history.results.map { it.position } shouldContainExactly listOf(1, 5)
        // Sony pos 1 = $18, Masters pos 5 = $7 → totals = $25
        history.totalEarnings.compareTo(BigDecimal(25)) shouldBe 0
    }

    test("getGolferHistory floors a team-event tail-tie partner share at tieFloor × multiplier") {
        // Three teams tied at position 10 in a Zurich-style team event: ESPN
        // surfaces six partner rows (numTied=6 → tiedUnits=3). Average of
        // positions 10-12 is $2/3 ≈ $0.6667; halved per partner ≈ $0.33. The
        // floor bumps the modal value back to $1 so it matches what the
        // persisted scoring path pays a 100% owner.
        val zurich = tournamentFixture(MASTERS_ID, "Zurich Classic", "2026-04-23", isTeamEvent = true)
        val golfer = golferFixture("d99", "Matt", "Fitzpatrick")
        val partners = (1..5).map { idx -> golferFixture("d9$idx", "Pard$idx", "Tied") }
        val fixture =
            Fixture(
                initialTournaments = listOf(zurich),
                initialGolfers = listOf(golfer) + partners,
                initialResults =
                    listOf(resultFixture(MASTERS_ID, golfer.id, position = 10)) +
                        partners.map { resultFixture(MASTERS_ID, it.id, position = 10) },
            )

        val history = fixture.service.getGolferHistory(SEASON_ID, golfer.id).orFail()

        history.results.single().earnings.compareTo(BigDecimal.ONE) shouldBe 0
    }

    // ========== getReport live overlay ==========

    test("getReport with live=true and no ESPN data returns the base report unchanged (no live flag)") {
        val masters =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
                .copy(status = TournamentStatus.InProgress)
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()
        // ESPN gave nothing back → overlay degraded silently, base report returned with live flag still null.
        report.live shouldBe null
    }

    test("getReport (non-live) populates the leaderboard with round-by-round + total-strokes from persisted results") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val rosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1))
        val winnerResult =
            resultFixture(
                tournamentId = MASTERS_ID,
                golferId = winner.id,
                position = 1,
                scoreToPar = -12,
                totalStrokes = 276,
                rounds = listOf(68, 70, 69, 69),
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = rosters,
                initialResults = listOf(winnerResult),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail()

        val leader = report.liveLeaderboard.single { it.position == 1 }
        leader.players shouldContainExactly listOf(LeaderboardPlayer("Scottie Scheffler", listOf("BROWN")))
        leader.roundScores shouldContainExactly listOf(68, 70, 69, 69)
        leader.totalStrokes shouldBe 276
        leader.scorecardKey.shouldBeNull()
        leader.rostered shouldBe true
    }

    test("getScorecards reads the card an import saved, by the key its leaderboard row carries") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val fixture = Fixture(initialTournaments = listOf(masters), initialGolfers = listOf(winner))
        fixture.storeScorecards(winner, cardWithOpeningScore(3))

        fixture.cardsByRow(live = false) shouldBe mapOf("Scottie Scheffler" to cardWithOpeningScore(3))
    }

    test("getReport lists every team rostering a split golfer on the persisted leaderboard") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val shared = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(shared),
                initialRosters =
                    listOf(
                        rosterEntry(TEAM_A.id, shared.id, draftRound = 1),
                        rosterEntry(TEAM_B.id, shared.id, draftRound = 1),
                    ),
                initialResults = listOf(resultFixture(MASTERS_ID, shared.id, position = 1)),
            )

        val leaderboard = fixture.service.getReport(SEASON_ID, MASTERS_ID).orFail().liveLeaderboard

        leaderboard.map { it.players } shouldContainExactly
            listOf(listOf(LeaderboardPlayer("Scottie Scheffler", listOf(TEAM_A.teamName, TEAM_B.teamName))))
    }

    test("getReport is not finalizable while an earlier tournament in the season is unfinalized") {
        val sonyInProgress = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15", status = TournamentStatus.InProgress)
        val mastersInProgress =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", status = TournamentStatus.InProgress)
        val fixture = Fixture(initialTournaments = listOf(sonyInProgress, mastersInProgress))

        fixture.mastersReport().finalizable shouldBe false
    }

    test("getReport is finalizable for a tournament reset without auto-finalize once every earlier one is finalized") {
        val fixture = mastersInPlayAfterFinalizedSony(autoFinalize = false)

        fixture.mastersReport().finalizable shouldBe true
        fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail().finalizable shouldBe true
    }

    test("getReport is finalizable for an unlinked tournament once every earlier one is finalized") {
        val unlinked = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", status = TournamentStatus.InProgress)

        Fixture(initialTournaments = listOf(unlinked)).mastersReport().finalizable shouldBe true
    }

    test("getReport is not finalizable for a tournament a live read finalizes") {
        val fixture = mastersInPlayAfterFinalizedSony()

        fixture.mastersReport().finalizable shouldBe false
        fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail().finalizable shouldBe false
    }

    test("getReport of a finalized tournament is not finalizable") {
        val fixture = Fixture(initialTournaments = listOf(tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")))

        fixture.mastersReport().finalizable shouldBe false
    }

    test("getReport with live=true before anyone tees off is not finalizable") {
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val fixture =
            liveFieldFixture(
                field = listOf(notTeedOffRow("espn-p1", "Scottie Scheffler")),
                picks = listOf(TEAM_A to scottie),
                autoFinalize = false,
            )

        fixture.mastersReport().finalizable shouldBe true
        fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail().finalizable shouldBe false
    }

    test("getSeasonReport is not finalizable, whatever its tournaments' state") {
        val fixture = mastersInPlayAfterFinalizedSony(autoFinalize = false)

        fixture.service.getSeasonReport(SEASON_ID).orFail().finalizable shouldBe false
    }

    test("getReport with live=true on a completed tournament skips the ESPN call entirely") {
        val mastersDone =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
                .copy(status = TournamentStatus.Completed, pgaTournamentId = "espn-masters")
        val fixture =
            Fixture(
                initialTournaments = listOf(mastersDone),
                initialTeams = listOf(TEAM_A, TEAM_B),
            )

        fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true)
            .shouldBeInstanceOf<Result.Ok<WeeklyReport>>()

        fixture.espnClient.fetchCalls shouldBe emptyList<LocalDate>()
    }

    test("getReport with live=true before anyone tees off marks the field's cells, lists it unplaced, pays nothing") {
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val absent = golferFixture("202", "Not", "Entered").copy(pgaPlayerId = "espn-p9")
        val preStart =
            listOf(
                notTeedOffRow("espn-p1", "Scottie Scheffler"),
                notTeedOffRow("espn-p2", "Nobody's Pick"),
                notTeedOffRow("espn-p3", "Nobody's Other Pick"),
            )
        val fixture = liveFieldFixture(field = preStart, picks = listOf(TEAM_A to scottie, TEAM_B to absent))

        val stored = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = false).orFail()
        val live = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()

        fun unplaced(
            name: String,
            vararg teamNames: String,
        ) = LiveLeaderboardEntry(
            position = null,
            scoreToPar = null,
            players = listOf(LeaderboardPlayer(name, teamNames.toList())),
        )
        live shouldBe
            stored.copy(
                teams =
                    stored.teams.map { team ->
                        team.copy(cells = team.cells.map { cell -> cell.copy(inField = cell.golferId == scottie.id) })
                    },
                awaitingTeeOff = true,
                liveLeaderboard =
                    listOf(
                        unplaced("Scottie Scheffler", TEAM_A.teamName),
                        unplaced("Nobody's Pick"),
                        unplaced("Nobody's Other Pick"),
                    ),
            )
    }

    test("getReport with live=true overlays projected ESPN earnings onto cells and sets live=true") {
        val winner = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val mastersInProgress =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
                .copy(status = TournamentStatus.InProgress, pgaTournamentId = "espn-masters")
        val rosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1))
        val espnEvent =
            EspnTournament(
                espnId = "espn-masters",
                name = "The Masters",
                completed = false,
                competitors =
                    listOf(
                        EspnCompetitor(
                            espnId = "espn-p1",
                            name = "Scottie Scheffler",
                            order = 1,
                            displayScore = "-12",
                            scoreToPar = -12,
                            totalStrokes = 270,
                            roundScores = listOf(68, 68, 67),
                            position = 1,
                            status = EspnStatus.Active,
                            isTeamPartner = false,
                            pairKey = null,
                        ),
                    ),
                isTeamEvent = false,
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(mastersInProgress),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = rosters,
                espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(espnEvent)),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()

        report.live shouldBe true
        val a = report.teams.single { it.teamId == TEAM_A.id }
        a.cells.first { it.round == 1 }.earnings.compareTo(BigDecimal(18)) shouldBe 0
        a.cells.first { it.round == 1 }.positionLabel shouldBe "1"
        a.cells.first { it.round == 1 }.finish shouldBe ReportCellFinish(position = 1, tied = false)
        // Zero-sum: A weekly = 18*2-18 = +18; B weekly = 0*2-18 = -18
        a.weeklyTotal.compareTo(BigDecimal(18)) shouldBe 0
    }

    test("getReport with live=true marks a pick yet to tee off as in the field and pays only the one who has") {
        val leader = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val later = golferFixture("202", "Rory", "McIlroy").copy(pgaPlayerId = "espn-p2")
        val field =
            listOf(espnRow("espn-p1", "Scottie Scheffler", position = 1), notTeedOffRow("espn-p2", "Rory McIlroy"))
        val fixture = liveFieldFixture(field = field, picks = listOf(TEAM_A to leader, TEAM_B to later))

        val cells = fixture.roundOneCells(live = true)

        cells.single { it.golferId == leader.id }.let { it.inField to it.earnings.toInt() } shouldBe (true to 18)
        cells.single { it.golferId == later.id }.let { it.inField to it.earnings.toInt() } shouldBe (true to 0)
    }

    test("getReport with live=true marks a rostered golfer tied with an undrafted one on ESPN's board") {
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val sharedSecond =
            listOf(
                espnRow("espn-p0", "Leader", position = 1),
                espnRow("espn-p1", "Scottie Scheffler", position = 2),
                espnRow("espn-p2", "Nobody's Pick", position = 2),
            )
        val fixture = liveFieldFixture(field = sharedSecond, picks = listOf(TEAM_A to scottie))

        val brownCell = fixture.roundOneCells(live = true).single { it.golferId == scottie.id }

        brownCell.finish shouldBe ReportCellFinish(position = 2, tied = true)
        brownCell.positionLabel shouldBe "T2"
    }

    test("getReport with live=true leaves a golfer two teams share untied when he leads alone") {
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val fixture =
            liveFieldFixture(
                field = listOf(espnRow("espn-p1", "Scottie Scheffler", position = 1)),
                picks = listOf(TEAM_A to scottie, TEAM_B to scottie),
            )

        val cells = fixture.roundOneCells(live = true)

        cells.map { it.finish } shouldContainExactly List(2) { ReportCellFinish(position = 1, tied = false) }
        cells.map { it.positionLabel } shouldContainExactly listOf("1", "1")
    }

    test("getReport with live=true leaves a team event's rostered partners untied when their pair leads alone") {
        val novak = golferFixture("201", "Andrew", "Novak")
        val griffin = golferFixture("202", "Ben", "Griffin")
        val leadingPair =
            listOf(
                espnRow("team:t1:0", "Novak", position = 1, pairKey = "team:t1"),
                espnRow("team:t1:1", "Griffin", position = 1, pairKey = "team:t1"),
            )
        val fixture = liveFieldFixture(field = leadingPair, picks = listOf(TEAM_A to novak, TEAM_B to griffin))

        val cells = fixture.roundOneCells(live = true)

        cells.map { it.finish } shouldContainExactly List(2) { ReportCellFinish(position = 1, tied = false) }
        cells.map { it.positionLabel } shouldContainExactly listOf("1", "1")
    }

    test("getReport with live=true populates the liveLeaderboard from ESPN's full competitor list") {
        val mastersInProgress =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
                .copy(status = TournamentStatus.InProgress, pgaTournamentId = "espn-masters")
        val espnEvent =
            EspnTournament(
                espnId = "espn-masters",
                name = "The Masters",
                completed = false,
                competitors =
                    listOf(
                        EspnCompetitor(
                            espnId = "p1",
                            name = "Leader",
                            order = 1,
                            displayScore = "-12",
                            scoreToPar = -12,
                            totalStrokes = 270,
                            roundScores = listOf(68, 68, 67),
                            position = 1,
                            status = EspnStatus.Active,
                            isTeamPartner = false,
                            pairKey = null,
                        ),
                        EspnCompetitor(
                            espnId = "p2",
                            name = "Runner-up",
                            order = 2,
                            displayScore = "-10",
                            scoreToPar = -10,
                            totalStrokes = 272,
                            roundScores = listOf(68, 68, 68),
                            position = 2,
                            status = EspnStatus.Active,
                            isTeamPartner = false,
                            pairKey = null,
                        ),
                    ),
                isTeamEvent = false,
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(mastersInProgress),
                initialTeams = listOf(TEAM_A),
                espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(espnEvent)),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()

        report.liveLeaderboard.map { row -> row.players.map { it.name } } shouldContainExactly
            listOf(listOf("Leader"), listOf("Runner-up"))
        report.liveLeaderboard.forEach { it.rostered shouldBe false }
    }

    test("getScorecards with live=true reads each row's own card, whether or not its competitor matched a golfer") {
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "p1")
        val fixture =
            liveFieldFixture(
                field =
                    listOf(
                        espnRow("p1", "Scottie Scheffler", position = 1).copy(scorecards = cardWithOpeningScore(3)),
                        espnRow("p2", "Unknown Qualifier", position = 2).copy(scorecards = cardWithOpeningScore(5)),
                        espnRow("p3", "No Holes Sent", position = 3),
                    ),
                picks = listOf(TEAM_A to scottie),
            )

        fixture.cardsByRow(live = true) shouldBe
            mapOf(
                "Scottie Scheffler" to cardWithOpeningScore(3),
                "Unknown Qualifier" to cardWithOpeningScore(5),
                "No Holes Sent" to null,
            )
    }

    test("getScorecards with live=true reads a team row's one card for both partners") {
        val fixture =
            liveFieldFixture(
                field =
                    listOf("Rory McIlroy" to "team:401:0", "Shane Lowry" to "team:401:1").map { (name, espnId) ->
                        espnRow(espnId, name, position = 1, pairKey = "team:401")
                            .copy(scorecards = cardWithOpeningScore(3))
                    },
                picks = emptyList(),
            )

        fixture.cardsByRow(live = true) shouldBe mapOf("Rory McIlroy" to cardWithOpeningScore(3))
    }

    test("a matched golfer's row keeps its scorecard key once its live event is finalized, then reads the stored card") {
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "p1")
        val fixture =
            liveFieldFixture(
                field =
                    listOf(espnRow("p1", "Scottie Scheffler", position = 1).copy(scorecards = cardWithOpeningScore(3))),
                picks = listOf(TEAM_A to scottie),
            )
        val liveRow = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail().liveLeaderboard.single()

        fixture.storeScorecards(scottie, cardWithOpeningScore(4))

        fixture.mastersReport().liveLeaderboard.single().scorecardKey shouldBe liveRow.scorecardKey
        fixture.cardsByRow(live = false) shouldBe mapOf("Scottie Scheffler" to cardWithOpeningScore(4))
        fixture.cardsByRow(live = true) shouldBe mapOf("Scottie Scheffler" to cardWithOpeningScore(3))
    }

    test("two live team rows whose surname-only partners match one golfer each open their own card") {
        val smith = golferFixture("201", "Jordan", "Smith")
        val fixture =
            liveFieldFixture(
                field =
                    listOf(
                        espnRow("team:401:0", "Smith", position = 1, pairKey = "team:401")
                            .copy(scorecards = cardWithOpeningScore(3)),
                        espnRow("team:401:1", "Brown", position = 1, pairKey = "team:401"),
                        espnRow("team:402:0", "Smith", position = 2, pairKey = "team:402")
                            .copy(scorecards = cardWithOpeningScore(5)),
                        espnRow("team:402:1", "Green", position = 2, pairKey = "team:402"),
                    ),
                picks = listOf(TEAM_A to smith),
            )

        val rows = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail().liveLeaderboard

        rows.map { row ->
            fixture.service.getScorecards(SEASON_ID, MASTERS_ID, row.scorecardKey.shouldNotBeNull(), live = true)
                .orFail()
        } shouldBe listOf(cardWithOpeningScore(3), cardWithOpeningScore(5))
    }

    test("a row that matched no golfer reads its stored card once finalize has created one") {
        val qualifier = golferFixture("201", "New", "Qualifier").copy(pgaPlayerId = "777")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val fixture = Fixture(initialTournaments = listOf(masters), initialGolfers = listOf(qualifier))
        fixture.storeScorecards(qualifier, cardWithOpeningScore(3))

        fixture.service.getScorecards(SEASON_ID, MASTERS_ID, ScorecardKey("777"), live = true).orFail() shouldBe
            cardWithOpeningScore(3)
    }

    test("a live team row that matched no golfer reads its team's stored card once finalize has run") {
        val live =
            liveFieldFixture(
                field =
                    listOf("Smith", "Brown").mapIndexed { index, surname ->
                        espnRow("team:401:$index", surname, position = 1, pairKey = "team:401")
                            .copy(scorecards = cardWithOpeningScore(3))
                    },
                picks = emptyList(),
            )
        val key =
            live.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()
                .liveLeaderboard.single().scorecardKey.shouldNotBeNull()
        val (smith, rival) = listOf(golferFixture("201", "", "Smith"), golferFixture("202", "", "Rival"))
        val finalized =
            Fixture(
                initialTournaments = listOf(tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")),
                initialGolfers = listOf(rival, smith),
            )
        finalized.storeScorecards(rival, cardWithOpeningScore(5), pairKey = "team:402")
        finalized.storeScorecards(smith, cardWithOpeningScore(3), pairKey = "team:401")

        finalized.service.getScorecards(SEASON_ID, MASTERS_ID, key, live = true).orFail() shouldBe
            cardWithOpeningScore(3)
    }

    test("getScorecards with live=true reads the stored card when ESPN has no such event") {
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val inPlay = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", status = TournamentStatus.InProgress)
        val fixture = Fixture(initialTournaments = listOf(inPlay), initialGolfers = listOf(winner))
        fixture.storeScorecards(winner, cardWithOpeningScore(3))

        fixture.cardsByRow(live = true) shouldBe mapOf("Scottie Scheffler" to cardWithOpeningScore(3))
        fixture.espnClient.fetchCalls.shouldNotBeEmpty()
    }

    test("getScorecards with live=true before anyone tees off reads the field's cards, not a stored one") {
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "p1")
        val fixture =
            liveFieldFixture(
                field = listOf(notTeedOffRow("p1", "Scottie Scheffler")),
                picks = listOf(TEAM_A to scottie),
            )
        fixture.storeScorecards(scottie, cardWithOpeningScore(3))

        fixture.service.getScorecards(SEASON_ID, MASTERS_ID, ScorecardKey(scottie.id), live = true)
            .orFail()
            .shouldBeEmpty()
    }

    test("getScorecards with live=true reads the stored card when the event has no field yet") {
        val scottie = golferFixture("201", "Scottie", "Scheffler")
        val fixture = liveFieldFixture(field = emptyList(), picks = listOf(TEAM_A to scottie))
        fixture.storeScorecards(scottie, cardWithOpeningScore(3))

        fixture.cardsByRow(live = true) shouldBe mapOf("Scottie Scheffler" to cardWithOpeningScore(3))
    }

    test("getScorecards with live=true on a completed tournament reads the stored card without asking ESPN") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09").copy(pgaTournamentId = "espn-masters")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val fixture = Fixture(initialTournaments = listOf(masters), initialGolfers = listOf(winner))
        fixture.storeScorecards(winner, cardWithOpeningScore(3))

        fixture.cardsByRow(live = true) shouldBe mapOf("Scottie Scheffler" to cardWithOpeningScore(3))
        fixture.espnClient.fetchCalls.shouldBeEmpty()
    }

    test("getScorecards reads a key that names no competitor as no card, live or not") {
        val fixture =
            liveFieldFixture(
                field = listOf(espnRow("p1", "Leader", position = 1).copy(scorecards = cardWithOpeningScore(3))),
                picks = emptyList(),
            )
        val absent = listOf(ScorecardKey("p9"), ScorecardKey(golferFixture("999", "Not", "Entered").id))

        absent.forAll { key ->
            fixture.service.getScorecards(SEASON_ID, MASTERS_ID, key, live = true).orFail().shouldBeEmpty()
            fixture.service.getScorecards(SEASON_ID, MASTERS_ID, key).orFail().shouldBeEmpty()
        }
    }

    test("getScorecards returns SeasonNotFound and TournamentNotFound when the id doesn't exist") {
        val key = ScorecardKey("p1")

        Fixture(seedSeason = false).service.getScorecards(SEASON_ID, MASTERS_ID, key) shouldBe
            Result.Err(ReportError.SeasonNotFound(SEASON_ID))
        Fixture().service.getScorecards(SEASON_ID, MASTERS_ID, key) shouldBe
            Result.Err(ReportError.TournamentNotFound(MASTERS_ID))
    }

    test("getReport with live=true sends each leaderboard row its golfer's progress, teed off or not") {
        val playing = RoundProgress.Playing.of(holesPlayed = 7)
        val notStarted =
            RoundProgress.NotStarted(teeTime = Instant.parse("2026-04-09T17:10:00Z"), zone = EventZone.Eastern)
        val fixture =
            liveFieldFixture(
                field =
                    listOf(
                        espnRow(espnId = "p1", name = "Leader", position = 1).copy(currentRound = playing),
                        notTeedOffRow(espnId = "p2", name = "Late Wave").copy(currentRound = notStarted),
                    ),
                picks = emptyList(),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()

        report.liveLeaderboard.map { it.position to it.currentRound } shouldContainExactly
            listOf(1 to playing, null to notStarted)
    }

    test("getRankings with live=true through the tournament in play appends a starred projected column") {
        val winner = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val mastersInProgress =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", week = "15")
                .copy(status = TournamentStatus.InProgress, pgaTournamentId = "espn-masters")
        val espnEvent =
            EspnTournament(
                espnId = "espn-masters",
                name = "The Masters",
                completed = false,
                competitors =
                    listOf(
                        EspnCompetitor(
                            espnId = "espn-p1",
                            name = "Scottie Scheffler",
                            order = 1,
                            displayScore = "-12",
                            scoreToPar = -12,
                            totalStrokes = 270,
                            roundScores = listOf(68, 68, 67),
                            position = 1,
                            status = EspnStatus.Active,
                            isTeamPartner = false,
                            pairKey = null,
                        ),
                    ),
                isTeamEvent = false,
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(mastersInProgress),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1)),
                espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(espnEvent)),
            )

        val rankings = fixture.service.getRankings(SEASON_ID, throughTournamentId = MASTERS_ID, live = true).orFail()
        rankings.live shouldBe true
        rankings.tournamentNames shouldContainExactly listOf("The Masters *")
        rankings.weeks shouldContainExactly listOf("15")
        val a = rankings.teams.single { it.teamId == TEAM_A.id }
        a.subtotal.compareTo(BigDecimal(18)) shouldBe 0
    }

    test("getSeasonReport with a tournament in play counts the finalized one alone and never asks ESPN") {
        val fixture = mastersInPlayAfterFinalizedSony()

        val report = fixture.service.getSeasonReport(SEASON_ID).orFail()

        report.live shouldBe null
        val leaderCell = report.teams.single { it.teamId == TEAM_A.id }.cells.single { it.round == 1 }
        leaderCell.earnings.compareTo(BigDecimal(18)) shouldBe 0
        leaderCell.seasonTopTens shouldBe 1
        fixture.espnClient.fetchCalls shouldBe emptyList<LocalDate>()
    }

    test("getRankings with live=true and no through returns the finalized-only rankings without asking ESPN") {
        val fixture = mastersInPlayAfterFinalizedSony()

        val rankings = fixture.service.getRankings(SEASON_ID, live = true)

        rankings shouldBe fixture.service.getRankings(SEASON_ID)
        fixture.espnClient.fetchCalls shouldBe emptyList<LocalDate>()
    }

    test("getPlayerRankings with live=true and no through returns the finalized-only rankings without asking ESPN") {
        val fixture = mastersInPlayAfterFinalizedSony()

        val rankings = fixture.service.getPlayerRankings(SEASON_ID, live = true)

        rankings shouldBe fixture.service.getPlayerRankings(SEASON_ID)
        fixture.espnClient.fetchCalls shouldBe emptyList<LocalDate>()
    }

    test("getReport with live=true on a completed tournament does not call the live overlay (no live flag set)") {
        val completedMasters =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
                .copy(status = TournamentStatus.Completed, pgaTournamentId = "espn-masters")
        val scottie = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val fixture =
            Fixture(
                initialTournaments = listOf(completedMasters),
                initialTeams = listOf(TEAM_A),
                initialGolfers = listOf(scottie),
                initialRosters = listOf(rosterEntry(TEAM_A.id, scottie.id, draftRound = 1)),
                // ESPN data present but selected tournament is already completed so overlay should skip.
                espnByDate =
                    mapOf(
                        LocalDate.parse("2026-04-09") to
                            listOf(
                                EspnTournament(
                                    espnId = "espn-masters",
                                    name = "The Masters",
                                    completed = true,
                                    competitors = listOf(espnRow("espn-p1", "Scottie Scheffler", position = 1)),
                                    isTeamEvent = false,
                                ),
                            ),
                    ),
            )

        val report = fixture.service.getReport(SEASON_ID, MASTERS_ID, live = true).orFail()
        report.live shouldBe null
        report.teams.single().cells.single { it.golferId == scottie.id }.inField shouldBe false
    }

    test("getPlayerRankings returns SeasonNotFound when the season id doesn't exist") {
        val fixture = Fixture(seedSeason = false)
        fixture.service.getPlayerRankings(SEASON_ID) shouldBe
            Result.Err(ReportError.SeasonNotFound(SEASON_ID))
    }

    test("getPlayerRankings returns TournamentNotFound when the through cutoff doesn't exist") {
        val fixture = Fixture()
        val ghost = TournamentId(UUID.fromString("00000000-0000-0000-0000-000000000fff"))
        fixture.service.getPlayerRankings(SEASON_ID, throughTournamentId = ghost) shouldBe
            Result.Err(ReportError.TournamentNotFound(ghost))
    }

    test("getPlayerRankings sums earnings + counts top-tens for drafted golfers across tournaments") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1)),
                initialScores =
                    listOf(
                        scoreFixture(TEAM_A.id, SONY_ID, winner.id, BigDecimal(18), position = 1),
                        scoreFixture(TEAM_A.id, MASTERS_ID, winner.id, BigDecimal(18), position = 1),
                    ),
            )

        val rankings = fixture.service.getPlayerRankings(SEASON_ID).orFail()

        rankings.players shouldHaveSize 1
        val row = rankings.players.single()
        row.golferId shouldBe winner.id
        row.name shouldBe "Scottie Scheffler"
        row.topTens shouldBe 2
        row.totalEarnings.compareTo(BigDecimal(36)) shouldBe 0
        row.teamName shouldBe TEAM_A.teamName
        row.draftRound shouldBe 1
    }

    test("getPlayerRankings counts each (team, finish) pair when multiple teams roster the same golfer") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters =
                    listOf(
                        rosterEntry(TEAM_A.id, winner.id, draftRound = 1, ownershipPct = BigDecimal(50)),
                        rosterEntry(TEAM_B.id, winner.id, draftRound = 2, ownershipPct = BigDecimal(50)),
                    ),
                initialScores =
                    listOf(
                        scoreFixture(TEAM_A.id, SONY_ID, winner.id, BigDecimal(9), position = 1),
                        scoreFixture(TEAM_B.id, SONY_ID, winner.id, BigDecimal(9), position = 1),
                    ),
            )

        val rankings = fixture.service.getPlayerRankings(SEASON_ID).orFail()

        val row = rankings.players.single { it.golferId == winner.id }
        // Two teams rostered the golfer who top-10'd once → 2 (team, finish) pairs,
        // each contributing the team's ownership-adjusted slice.
        row.topTens shouldBe 2
        row.totalEarnings.compareTo(BigDecimal(18)) shouldBe 0
    }

    test("getPlayerRankings surfaces undrafted top-10 finishers keyed by display name with no team") {
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val undraftedGolfer = golferFixture("d02", "Phil", "Mickelson")
        val fixture =
            Fixture(
                initialTournaments = listOf(masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(undraftedGolfer),
                initialRosters = emptyList(),
                initialResults =
                    listOf(
                        resultFixture(
                            tournamentId = MASTERS_ID,
                            golferId = undraftedGolfer.id,
                            position = 5,
                        ),
                    ),
                initialScores = emptyList(),
            )

        val rankings = fixture.service.getPlayerRankings(SEASON_ID).orFail()

        val row = rankings.players.single()
        row.golferId shouldBe null
        row.name shouldBe "P. Mickelson"
        row.topTens shouldBe 1
        row.teamName shouldBe null
        row.draftRound shouldBe null
    }

    test("getPlayerRankings counts each tournament a golfer has a result in once, top 10 or not") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val shared = golferFixture("d01", "Scottie", "Scheffler")
        val undraftedGolfer = golferFixture("d02", "Phil", "Mickelson")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(shared, undraftedGolfer),
                initialRosters =
                    listOf(
                        rosterEntry(TEAM_A.id, shared.id, draftRound = 1, ownershipPct = BigDecimal(50)),
                        rosterEntry(TEAM_B.id, shared.id, draftRound = 2, ownershipPct = BigDecimal(50)),
                    ),
                initialResults =
                    listOf(
                        resultFixture(SONY_ID, shared.id, position = 1),
                        resultFixture(MASTERS_ID, shared.id, position = 40),
                        resultFixture(SONY_ID, undraftedGolfer.id, position = null),
                        resultFixture(MASTERS_ID, undraftedGolfer.id, position = 5),
                    ),
                initialScores =
                    listOf(
                        scoreFixture(TEAM_A.id, SONY_ID, shared.id, BigDecimal(9), position = 1),
                        scoreFixture(TEAM_B.id, SONY_ID, shared.id, BigDecimal(9), position = 1),
                    ),
            )

        val players = fixture.service.getPlayerRankings(SEASON_ID).orFail().players

        val drafted = players.single { it.golferId == shared.id }
        drafted.topTens shouldBe 2
        drafted.eventsPlayed shouldBe 2
        players.single { it.name == "P. Mickelson" }.eventsPlayed shouldBe 2
    }

    test("getPlayerRankings respects the through cutoff and excludes later tournaments") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val masters = tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09")
        val winner = golferFixture("d01", "Scottie", "Scheffler")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony, masters),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1)),
                initialScores =
                    listOf(
                        scoreFixture(TEAM_A.id, SONY_ID, winner.id, BigDecimal(18), position = 1),
                        scoreFixture(TEAM_A.id, MASTERS_ID, winner.id, BigDecimal(18), position = 1),
                    ),
            )

        val throughSony = fixture.service.getPlayerRankings(SEASON_ID, throughTournamentId = SONY_ID).orFail()

        val row = throughSony.players.single()
        row.topTens shouldBe 1
        row.totalEarnings.compareTo(BigDecimal(18)) shouldBe 0
    }

    test("getPlayerRankings with live=true through the tournament in play folds projections onto drafted golfers") {
        val winner = golferFixture("201", "Scottie", "Scheffler").copy(pgaPlayerId = "espn-p1")
        val mastersInProgress =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", week = "15")
                .copy(status = TournamentStatus.InProgress, pgaTournamentId = "espn-masters")
        val espnEvent =
            EspnTournament(
                espnId = "espn-masters",
                name = "The Masters",
                completed = false,
                competitors =
                    listOf(
                        EspnCompetitor(
                            espnId = "espn-p1",
                            name = "Scottie Scheffler",
                            order = 1,
                            displayScore = "-12",
                            scoreToPar = -12,
                            totalStrokes = 270,
                            roundScores = listOf(68, 68, 67),
                            position = 1,
                            status = EspnStatus.Active,
                            isTeamPartner = false,
                            pairKey = null,
                        ),
                    ),
                isTeamEvent = false,
            )
        val fixture =
            Fixture(
                initialTournaments = listOf(mastersInProgress),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(winner),
                initialRosters = listOf(rosterEntry(TEAM_A.id, winner.id, draftRound = 1)),
                espnByDate = mapOf(LocalDate.parse("2026-04-09") to listOf(espnEvent)),
            )

        val rankings =
            fixture.service.getPlayerRankings(SEASON_ID, throughTournamentId = MASTERS_ID, live = true).orFail()

        rankings.live shouldBe true
        val row = rankings.players.single { it.golferId == winner.id }
        row.topTens shouldBe 1
        row.eventsPlayed shouldBe 1
        // First-place finish on multiplier=1.0 → $18 base payout for one rostering team.
        row.totalEarnings.compareTo(BigDecimal(18)) shouldBe 0
        row.teamName shouldBe TEAM_A.teamName
    }

    test("getPlayerRankings with live=true through the tournament in play says live=false when ESPN has no event") {
        val mastersInProgress =
            tournamentFixture(MASTERS_ID, "The Masters", "2026-04-09", week = "15")
                .copy(status = TournamentStatus.InProgress, pgaTournamentId = "espn-masters")
        val fixture = Fixture(initialTournaments = listOf(mastersInProgress), initialTeams = listOf(TEAM_A, TEAM_B))

        val rankings =
            fixture.service.getPlayerRankings(SEASON_ID, throughTournamentId = MASTERS_ID, live = true).orFail()

        fixture.espnClient.fetchCalls.shouldNotBeEmpty()
        rankings.live shouldBe false
    }

    test("getPlayerRankings with live=true through a completed tournament says live=false") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val fixture = Fixture(initialTournaments = listOf(sony), initialTeams = listOf(TEAM_A, TEAM_B))

        val rankings = fixture.service.getPlayerRankings(SEASON_ID, throughTournamentId = SONY_ID, live = true).orFail()

        rankings.live shouldBe false
    }

    test("getPlayerRankings sorts rows by earnings desc, then top-tens desc, then name asc") {
        val sony = tournamentFixture(SONY_ID, "Sony Open", "2026-01-15")
        val highEarner = golferFixture("d01", "Scottie", "Scheffler")
        val twoTopTens = golferFixture("d02", "Rory", "McIlroy")
        val fixture =
            Fixture(
                initialTournaments = listOf(sony),
                initialTeams = listOf(TEAM_A, TEAM_B),
                initialGolfers = listOf(highEarner, twoTopTens),
                initialRosters =
                    listOf(
                        rosterEntry(TEAM_A.id, highEarner.id, draftRound = 1),
                        rosterEntry(TEAM_B.id, twoTopTens.id, draftRound = 2),
                    ),
                initialScores =
                    listOf(
                        scoreFixture(TEAM_A.id, SONY_ID, highEarner.id, BigDecimal(20), position = 1),
                        scoreFixture(TEAM_B.id, SONY_ID, twoTopTens.id, BigDecimal(8), position = 5),
                    ),
            )

        val rankings = fixture.service.getPlayerRankings(SEASON_ID).orFail()

        rankings.players.map { it.name } shouldContainExactly listOf("Scottie Scheffler", "Rory McIlroy")
    }
})
