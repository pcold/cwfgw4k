package com.cwfgw.espn

import com.cwfgw.config.EspnConfig
import com.cwfgw.testing.espnClientOver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.SerializationException
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

private data class CompetitorFixture(
    val id: String,
    val name: String,
    val order: Int,
    val score: String,
    val statusId: String = "1",
    val roundScores: List<Int> = listOf(70, 70, 70, 70),
) {
    fun json(): String {
        val linescores = roundScores.joinToString(",") { """{"value":$it.0}""" }
        return """
            {
                "id": "$id",
                "order": $order,
                "score": "$score",
                "athlete": {"displayName": "$name"},
                "linescores": [$linescores],
                "status": {"type": {"id": "$statusId"}}
            }
            """.trimIndent()
    }
}

private fun competitor(
    id: String,
    name: String,
    order: Int,
    score: String,
): String = CompetitorFixture(id, name, order, score).json()

private fun teamCompetitor(
    id: String,
    teamName: String,
    order: Int,
    score: String,
    roundScores: List<Int> = listOf(62, 68, 67, 67),
): String {
    val linescores = roundScores.joinToString(",") { """{"value":$it.0}""" }
    return """
        {
            "id": "$id",
            "type": "team",
            "order": $order,
            "score": "$score",
            "team": {"displayName": "$teamName"},
            "linescores": [$linescores],
            "status": {"type": {"id": "1"}}
        }
        """.trimIndent()
}

private fun scoreboard(
    eventId: String = "401580123",
    eventName: String = "The Players Championship",
    completed: Boolean = true,
    competitors: List<String> = emptyList(),
): String =
    """
    {
      "events": [{
        "id": "$eventId",
        "name": "$eventName",
        "status": {"type": {"completed": $completed}},
        "competitions": [{"competitors": [${competitors.joinToString(",")}]}]
      }]
    }
    """.trimIndent()

// Build a (displayScore, scoreToPar) pair consistently so generated fixtures match the real parser's round-trip.
private data class ScoreFixture(val displayScore: String, val scoreToPar: Int)

private fun arbScore(): Arb<ScoreFixture> =
    Arb.int(-20..20).map { n ->
        val str =
            when {
                n == 0 -> "E"
                n > 0 -> "+$n"
                else -> n.toString()
            }
        ScoreFixture(displayScore = str, scoreToPar = n)
    }

private fun leaderboardCompetitor(
    espnId: String,
    order: Int,
    displayScore: String,
    scoreToPar: Int,
    pairKey: String? = null,
): EspnCompetitor =
    EspnCompetitor(
        espnId = espnId,
        name = "Player $espnId",
        order = order,
        displayScore = displayScore,
        scoreToPar = scoreToPar,
        totalStrokes = null,
        roundScores = emptyList(),
        position = 0,
        status = EspnStatus.Active,
        isTeamPartner = pairKey != null,
        pairKey = pairKey,
    )

private fun arbCompetitors(): Arb<List<EspnCompetitor>> =
    Arb.list(arbScore(), 1..13).map { scores ->
        scores.mapIndexed { idx, score ->
            EspnCompetitor(
                espnId = "c-$idx",
                name = "Player $idx",
                order = idx + 1,
                displayScore = score.displayScore,
                scoreToPar = score.scoreToPar,
                totalStrokes = null,
                roundScores = emptyList(),
                position = 0,
                status = EspnStatus.Active,
                isTeamPartner = false,
                pairKey = null,
            )
        }
    }

private val TEST_ESPN_CONFIG = EspnConfig(scoreboardCacheTtlSeconds = 300, scoreboardCacheMaxSize = 256)

private val MALFORMED_DATE: LocalDate = LocalDate.parse("2026-04-15")

private const val TRUNCATED_SCOREBOARD = """{"events":[{"id":"401580123","name":"""

private const val NO_COMPETITIONS_SCOREBOARD = """{"events":[{"id":"401580123","name":"The Players"}]}"""

class EspnClientSpec : FunSpec({

    // ----- parseScoreboard: worked examples -----

    test("parseScoreboard reads tournament id, name, and completed status") {
        val json =
            scoreboard(
                eventId = "401580999",
                eventName = "Masters Tournament",
                competitors = listOf(competitor("1", "Tiger Woods", 1, "-10")),
            )

        val t = parseScoreboard(json).single()

        t.espnId shouldBe "401580999"
        t.name shouldBe "Masters Tournament"
        t.completed shouldBe true
    }

    test("parseScoreboard reads competitor fields including totalStrokes from linescores") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        CompetitorFixture(
                            id = "42",
                            name = "Scottie Scheffler",
                            order = 1,
                            score = "-15",
                            roundScores = listOf(65, 67, 68, 66),
                        ).json(),
                    ),
            )

        val c = parseScoreboard(json).single().competitors.single()

        c.espnId shouldBe "42"
        c.name shouldBe "Scottie Scheffler"
        c.displayScore shouldBe "-15"
        c.scoreToPar shouldBe -15
        c.totalStrokes shouldBe 266
        c.roundScores shouldContainExactly listOf(65, 67, 68, 66)
    }

    test("unique scores get sequential positions") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        competitor("1", "Player A", 1, "-10"),
                        competitor("2", "Player B", 2, "-8"),
                        competitor("3", "Player C", 3, "-6"),
                    ),
            )

        parseScoreboard(json).single().competitors.map { it.position } shouldContainExactly listOf(1, 2, 3)
    }

    test("tied scores share position and the next slot skips the shared ones") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        competitor("1", "Player A", 1, "-10"),
                        competitor("2", "Player B", 2, "-8"),
                        competitor("3", "Player C", 3, "-8"),
                        competitor("4", "Player D", 4, "-6"),
                    ),
            )

        parseScoreboard(json).single().competitors.map { it.name to it.position } shouldContainExactly
            listOf("Player A" to 1, "Player B" to 2, "Player C" to 2, "Player D" to 4)
    }

    test("three-way tie shares position and the fourth competitor skips to position 4") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        competitor("1", "Player A", 1, "-10"),
                        competitor("2", "Player B", 2, "-7"),
                        competitor("3", "Player C", 3, "-7"),
                        competitor("4", "Player D", 4, "-7"),
                        competitor("5", "Player E", 5, "-5"),
                    ),
            )

        parseScoreboard(json).single().competitors.map { it.name to it.position } shouldContainExactly
            listOf(
                "Player A" to 1,
                "Player B" to 2,
                "Player C" to 2,
                "Player D" to 2,
                "Player E" to 5,
            )
    }

    test("positions follow score when ESPN's order field lags live rank") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        competitor("1", "Midfielder", 1, "-3"),
                        competitor("2", "Even Steven", 2, "E"),
                        competitor("3", "Leader", 3, "-9"),
                        competitor("4", "Runner Up", 4, "-8"),
                    ),
            )

        parseScoreboard(json).single().competitors.map { it.name to it.position } shouldContainExactly
            listOf(
                "Leader" to 1,
                "Runner Up" to 2,
                "Midfielder" to 3,
                "Even Steven" to 4,
            )
    }

    test("a competitor with no score at all sinks to the bottom of the leaderboard") {
        val scoredJson = competitor("1", "Leader", 1, "-5")
        val noScoreJson =
            """
            {
                "id": "2",
                "order": 2,
                "athlete": {"displayName": "Unknown Score"},
                "linescores": [],
                "status": {"type": {"id": "1"}}
            }
            """.trimIndent()
        val json = scoreboard(competitors = listOf(scoredJson, noScoreJson))

        val competitors = parseScoreboard(json).single().competitors
        competitors.first().name shouldBe "Leader"
        competitors.last().name shouldBe "Unknown Score"
        competitors.last().position shouldBe 2
    }

    test("even par E is parsed as scoreToPar = 0") {
        val json = scoreboard(competitors = listOf(competitor("1", "Even Player", 1, "E")))

        parseScoreboard(json).single().competitors.single().scoreToPar shouldBe 0
    }

    test("positive score is parsed without the plus sign") {
        val json = scoreboard(competitors = listOf(competitor("1", "Over Par", 1, "+3")))

        parseScoreboard(json).single().competitors.single().scoreToPar shouldBe 3
    }

    // ----- status handling -----

    test("active status (1) has madeCut = true") {
        val json = scoreboard(competitors = listOf(competitor("1", "Active", 1, "-1")))

        val c = parseScoreboard(json).single().competitors.single()
        c.status shouldBe EspnStatus.Active
        c.madeCut shouldBe true
    }

    test("cut status (2) has madeCut = false") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        CompetitorFixture(
                            id = "1",
                            name = "Cut Player",
                            order = 1,
                            score = "+5",
                            statusId = "2",
                            roundScores = listOf(75, 76),
                        ).json(),
                    ),
            )

        val c = parseScoreboard(json).single().competitors.single()
        c.status shouldBe EspnStatus.Cut
        c.madeCut shouldBe false
    }

    test("withdrawn status (3) has madeCut = false") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        CompetitorFixture(
                            id = "1",
                            name = "WD Player",
                            order = 1,
                            score = "+2",
                            statusId = "3",
                            roundScores = listOf(72),
                        ).json(),
                    ),
            )

        val c = parseScoreboard(json).single().competitors.single()
        c.status shouldBe EspnStatus.Withdrawn
        c.madeCut shouldBe false
    }

    test("unknown status codes decode to EspnStatus.Unknown and madeCut = false") {
        val json =
            scoreboard(
                competitors =
                    listOf(
                        CompetitorFixture(
                            id = "1",
                            name = "Mystery",
                            order = 1,
                            score = "E",
                            statusId = "99",
                        ).json(),
                    ),
            )

        val c = parseScoreboard(json).single().competitors.single()
        c.status shouldBe EspnStatus.Unknown
        c.madeCut shouldBe false
    }

    // ----- malformed competitor rows -----

    test("a competitor row missing both team.displayName and athlete.displayName is dropped") {
        val ghostRow =
            """
            {
                "id": "1",
                "order": 1,
                "score": "-5",
                "linescores": [],
                "status": {"type": {"id": "1"}}
            }
            """.trimIndent()
        val json = scoreboard(competitors = listOf(ghostRow, competitor("2", "Real Player", 2, "-3")))

        val competitors = parseScoreboard(json).single().competitors
        competitors.size shouldBe 1
        competitors.single().name shouldBe "Real Player"
    }

    test("a competitor row missing an id is dropped") {
        val ghostRow =
            """
            {
                "order": 1,
                "score": "-5",
                "athlete": {"displayName": "No Id"},
                "linescores": [],
                "status": {"type": {"id": "1"}}
            }
            """.trimIndent()
        val json = scoreboard(competitors = listOf(ghostRow, competitor("2", "Real Player", 2, "-3")))

        val competitors = parseScoreboard(json).single().competitors
        competitors.size shouldBe 1
        competitors.single().name shouldBe "Real Player"
    }

    // ----- team events -----

    test("team entry expands into two partner rows sharing position, score, and pairKey") {
        val json =
            scoreboard(
                eventName = "Zurich Classic",
                competitors = listOf(teamCompetitor("131066", "Novak/Griffin", 1, "-28")),
            )

        val tournament = parseScoreboard(json).single()

        tournament.isTeamEvent shouldBe true
        tournament.competitors.size shouldBe 2
        tournament.competitors.map { it.name } shouldContainExactly listOf("Novak", "Griffin")
        tournament.competitors.all { it.isTeamPartner } shouldBe true
        tournament.competitors.all { it.position == 1 } shouldBe true
        tournament.competitors.all { it.scoreToPar == -28 } shouldBe true
        tournament.competitors.map { it.espnId }.distinct().size shouldBe 2
        tournament.competitors.map { it.pairKey }.distinct() shouldContainExactly listOf("team:131066")
    }

    test("team-event positions advance by team count, not partner count") {
        // A tie below the lead stays a genuine shared finish (the lead itself is
        // playoff-resolved once complete — see the playoff tests below).
        val json =
            scoreboard(
                eventName = "Zurich Classic",
                competitors =
                    listOf(
                        teamCompetitor("1", "Novak/Griffin", 1, "-28"),
                        teamCompetitor("2", "Smith/Jones", 2, "-25"),
                        teamCompetitor("3", "Alpha/Beta", 3, "-25"),
                        teamCompetitor("4", "Gamma/Delta", 4, "-20"),
                    ),
            )

        val competitors = parseScoreboard(json).single().competitors
        competitors.count { it.position == 1 } shouldBe 2
        competitors.count { it.position == 2 } shouldBe 4
        competitors.count { it.position == 4 } shouldBe 2
    }

    test("non-team event does not mark isTeamEvent") {
        val json = scoreboard(competitors = listOf(competitor("1", "Scottie Scheffler", 1, "-10")))

        val tournament = parseScoreboard(json).single()
        tournament.isTeamEvent shouldBe false
        tournament.competitors.single().pairKey.shouldBeNull()
    }

    // ----- multi-event + empty -----

    test("parseScoreboard returns multiple tournaments from a multi-event response") {
        val json =
            """
            {
              "events": [
                {
                  "id": "100",
                  "name": "Event One",
                  "status": {"type": {"completed": true}},
                  "competitions": [{"competitors": [${competitor("1", "Player A", 1, "-5")}]}]
                },
                {
                  "id": "200",
                  "name": "Event Two",
                  "status": {"type": {"completed": false}},
                  "competitions": [{"competitors": [${competitor("2", "Player B", 1, "-3")}]}]
                }
              ]
            }
            """.trimIndent()

        val tournaments = parseScoreboard(json)
        tournaments.map { it.name } shouldContainExactly listOf("Event One", "Event Two")
        tournaments.map { it.completed } shouldContainExactly listOf(true, false)
    }

    test("parseScoreboard on an empty events array returns an empty list") {
        parseScoreboard("""{"events": []}""").shouldBeEmpty()
    }

    // ----- assignPositions: algebraic invariants -----

    test("assignPositions: output size equals input size") {
        checkAll(arbCompetitors(), Arb.boolean()) { competitors, completed ->
            assignPositions(competitors, completed = completed).size shouldBe competitors.size
        }
    }

    test("assignPositions: positions start at 1 for the best-scoring competitor") {
        checkAll(arbCompetitors(), Arb.boolean()) { competitors, completed ->
            assignPositions(competitors, completed = completed).minOf { it.position } shouldBe 1
        }
    }

    test("assignPositions: while live, any two competitors with the same displayScore share a position") {
        checkAll(arbCompetitors()) { competitors ->
            val byScore = assignPositions(competitors, completed = false).groupBy { it.displayScore }
            byScore.values.forEach { sharedScoreGroup ->
                sharedScoreGroup.map { it.position }.distinct().size shouldBe 1
            }
        }
    }

    test("assignPositions: a strictly better score never gets a strictly larger position") {
        checkAll(arbCompetitors(), Arb.boolean()) { competitors, completed ->
            val positioned = assignPositions(competitors, completed = completed)
            val pairs = positioned.flatMap { a -> positioned.map { b -> a to b } }
            pairs.forEach { (a, b) ->
                val aScore = a.scoreToPar
                val bScore = b.scoreToPar
                if (aScore != null && bScore != null && aScore < bScore) {
                    a.position shouldBeLessThanOrEqualTo b.position
                }
            }
        }
    }

    // ----- assignPositions: playoff resolution of a tie for the lead -----

    test("assignPositions: a completed tie for the lead is broken by order into 1st and 2nd") {
        val poston = leaderboardCompetitor(espnId = "poston", order = 1, displayScore = "-12", scoreToPar = -12)
        val gerard = leaderboardCompetitor(espnId = "gerard", order = 2, displayScore = "-12", scoreToPar = -12)
        val clark = leaderboardCompetitor(espnId = "clark", order = 3, displayScore = "-11", scoreToPar = -11)

        val positioned =
            assignPositions(listOf(gerard, poston, clark), completed = true)
                .associateBy { it.espnId }

        positioned.getValue("poston").position shouldBe 1
        positioned.getValue("gerard").position shouldBe 2
        positioned.getValue("clark").position shouldBe 3
    }

    test("assignPositions: a completed multi-way playoff gives the losers a shared 2nd behind the winner") {
        val penge = leaderboardCompetitor(espnId = "penge", order = 1, displayScore = "-16", scoreToPar = -16)
        val thorbjornsen =
            leaderboardCompetitor(espnId = "thorbjornsen", order = 2, displayScore = "-16", scoreToPar = -16)
        val li = leaderboardCompetitor(espnId = "li", order = 3, displayScore = "-16", scoreToPar = -16)
        val greyserman = leaderboardCompetitor(espnId = "greyserman", order = 4, displayScore = "-16", scoreToPar = -16)
        val koivun = leaderboardCompetitor(espnId = "koivun", order = 5, displayScore = "-14", scoreToPar = -14)

        val positioned =
            assignPositions(listOf(li, greyserman, penge, koivun, thorbjornsen), completed = true)
                .associateBy { it.espnId }

        positioned.getValue("penge").position shouldBe 1
        positioned.getValue("thorbjornsen").position shouldBe 2
        positioned.getValue("li").position shouldBe 2
        positioned.getValue("greyserman").position shouldBe 2
        positioned.getValue("koivun").position shouldBe 5
    }

    test("assignPositions: an unfinished tie for the lead stays shared (order is only tee-time live)") {
        val leaders =
            listOf(
                leaderboardCompetitor(espnId = "a", order = 1, displayScore = "-12", scoreToPar = -12),
                leaderboardCompetitor(espnId = "b", order = 2, displayScore = "-12", scoreToPar = -12),
            )

        assignPositions(leaders, completed = false).map { it.position } shouldContainExactly listOf(1, 1)
    }

    test("assignPositions: a completed team-event playoff keeps partners together at 1st and 2nd") {
        val winners =
            listOf(
                leaderboardCompetitor(
                    espnId = "w1",
                    order = 1,
                    displayScore = "-25",
                    scoreToPar = -25,
                    pairKey = "team:w",
                ),
                leaderboardCompetitor(
                    espnId = "w2",
                    order = 1,
                    displayScore = "-25",
                    scoreToPar = -25,
                    pairKey = "team:w",
                ),
            )
        val runnersUp =
            listOf(
                leaderboardCompetitor(
                    espnId = "r1",
                    order = 2,
                    displayScore = "-25",
                    scoreToPar = -25,
                    pairKey = "team:r",
                ),
                leaderboardCompetitor(
                    espnId = "r2",
                    order = 2,
                    displayScore = "-25",
                    scoreToPar = -25,
                    pairKey = "team:r",
                ),
            )

        val positioned =
            assignPositions(runnersUp + winners, completed = true).associateBy { it.espnId }

        positioned.getValue("w1").position shouldBe 1
        positioned.getValue("w2").position shouldBe 1
        positioned.getValue("r1").position shouldBe 2
        positioned.getValue("r2").position shouldBe 2
    }

    test("assignPositions: a completed tie below the lead stays a genuine shared finish") {
        val winner = leaderboardCompetitor(espnId = "winner", order = 1, displayScore = "-13", scoreToPar = -13)
        val tiedForSecond =
            listOf(
                leaderboardCompetitor(espnId = "x", order = 2, displayScore = "-11", scoreToPar = -11),
                leaderboardCompetitor(espnId = "y", order = 3, displayScore = "-11", scoreToPar = -11),
            )

        val positioned =
            assignPositions(listOf(winner) + tiedForSecond, completed = true)
                .associateBy { it.espnId }

        positioned.getValue("winner").position shouldBe 1
        positioned.getValue("x").position shouldBe 2
        positioned.getValue("y").position shouldBe 2
    }

    // ----- fetchScoreboard: HTTP layer via MockEngine -----

    test("fetchScoreboard issues a GET with dates=YYYYMMDD and decodes a 200 response") {
        var requestedUrl: String? = null
        val mockEngine =
            MockEngine { request ->
                requestedUrl = request.url.toString()
                respond(
                    content = scoreboard(competitors = listOf(competitor("1", "Rory", 1, "-10"))),
                    status = HttpStatusCode.OK,
                    headers = headersOf("Content-Type", "application/json"),
                )
            }
        val client = EspnClient(HttpClient(mockEngine), TEST_ESPN_CONFIG, baseUrl = "https://mock.test/scoreboard")

        val tournaments = client.fetchScoreboard(LocalDate.parse("2026-04-15"))

        requestedUrl shouldBe "https://mock.test/scoreboard?dates=20260415"
        tournaments.single().competitors.single().name shouldBe "Rory"
    }

    test("fetchScoreboard throws EspnUpstreamException with the upstream status on non-200") {
        val mockEngine =
            MockEngine { _ -> respondError(HttpStatusCode.InternalServerError, "upstream boom") }
        val client = EspnClient(HttpClient(mockEngine), TEST_ESPN_CONFIG, baseUrl = "https://mock.test/scoreboard")

        val thrown =
            shouldThrow<EspnUpstreamException> {
                client.fetchScoreboard(LocalDate.parse("2026-04-15"))
            }
        thrown.failure shouldBe EspnUpstreamFailure.BadStatus(HttpStatusCode.InternalServerError.value)
    }

    // ----- parseCalendar -----

    test("parseCalendar reads id, label, and startDate from leagues[0].calendar[]") {
        val json =
            """
            {
              "leagues": [{
                "calendar": [
                  {"id": "401580001", "label": "The Sentry", "startDate": "2026-01-02T00:00Z"},
                  {"id": "401580999", "label": "Masters Tournament", "startDate": "2026-04-09T00:00Z"}
                ]
              }]
            }
            """.trimIndent()

        val entries = parseCalendar(json)

        entries.map { it.id } shouldContainExactly listOf("401580001", "401580999")
        entries.getOrNull(1).shouldNotBeNull().label shouldBe "Masters Tournament"
        entries.getOrNull(1).shouldNotBeNull().startDate shouldBe "2026-04-09T00:00Z"
    }

    test("parseCalendar drops entries that are missing any of id, label, or startDate") {
        val json =
            """
            {
              "leagues": [{
                "calendar": [
                  {"id": "valid", "label": "OK", "startDate": "2026-04-09T00:00Z"},
                  {"id": "no-label", "startDate": "2026-04-15T00:00Z"},
                  {"label": "no-id", "startDate": "2026-04-22T00:00Z"},
                  {"id": "no-date", "label": "OK"}
                ]
              }]
            }
            """.trimIndent()

        parseCalendar(json).map { it.id } shouldContainExactly listOf("valid")
    }

    test("parseCalendar returns an empty list when leagues is missing") {
        parseCalendar("""{"events": []}""").shouldBeEmpty()
    }

    // ----- fetchCalendar HTTP layer -----

    test("fetchCalendar issues a GET to the base URL with no date parameter and decodes the calendar") {
        var requestedUrl: String? = null
        val mockEngine =
            MockEngine { request ->
                requestedUrl = request.url.toString()
                respond(
                    content =
                        """
                        {
                          "leagues": [{
                            "calendar": [
                              {"id": "401580001", "label": "Sentry", "startDate": "2026-01-02T00:00Z"}
                            ]
                          }]
                        }
                        """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf("Content-Type", "application/json"),
                )
            }
        val client = EspnClient(HttpClient(mockEngine), TEST_ESPN_CONFIG, baseUrl = "https://mock.test/scoreboard")

        val entries = client.fetchCalendar()

        requestedUrl shouldBe "https://mock.test/scoreboard"
        entries.single().label shouldBe "Sentry"
    }

    test("fetchCalendar throws EspnUpstreamException on a non-200 response") {
        val mockEngine =
            MockEngine { _ -> respondError(HttpStatusCode.BadGateway, "upstream") }
        val client = EspnClient(HttpClient(mockEngine), TEST_ESPN_CONFIG, baseUrl = "https://mock.test/scoreboard")

        val thrown = shouldThrow<EspnUpstreamException> { client.fetchCalendar() }
        thrown.failure shouldBe EspnUpstreamFailure.BadStatus(HttpStatusCode.BadGateway.value)
    }

    // ----- a 200 whose body does not parse -----

    test("fetchScoreboard reports a malformed body, caused by the decode failure, when ESPN's 200 is truncated") {
        val client = espnClientOver { respond(content = TRUNCATED_SCOREBOARD, status = HttpStatusCode.OK) }

        val thrown = shouldThrow<EspnUpstreamException> { client.fetchScoreboard(MALFORMED_DATE) }

        thrown.failure shouldBe EspnUpstreamFailure.MalformedBody
        thrown.cause.shouldBeInstanceOf<SerializationException>()
    }

    test("fetchCalendar reports a malformed body, caused by the decode failure, when ESPN's 200 is truncated") {
        val client = espnClientOver { respond(content = TRUNCATED_SCOREBOARD, status = HttpStatusCode.OK) }

        val thrown = shouldThrow<EspnUpstreamException> { client.fetchCalendar() }

        thrown.failure shouldBe EspnUpstreamFailure.MalformedBody
        thrown.cause.shouldBeInstanceOf<SerializationException>()
    }

    test("fetchScoreboard reports a malformed body when ESPN's 200 lists an event with no competitions") {
        val client = espnClientOver { respond(content = NO_COMPETITIONS_SCOREBOARD, status = HttpStatusCode.OK) }

        val thrown = shouldThrow<EspnUpstreamException> { client.fetchScoreboard(MALFORMED_DATE) }

        thrown.failure shouldBe EspnUpstreamFailure.MalformedBody
    }

    test("fetchScoreboard asks ESPN again after a malformed 200 instead of caching it") {
        val requests = AtomicInteger()
        val client =
            espnClientOver {
                val body =
                    if (requests.incrementAndGet() == 1) {
                        TRUNCATED_SCOREBOARD
                    } else {
                        scoreboard(competitors = listOf(competitor("1", "Rory", 1, "-10")))
                    }
                respond(content = body, status = HttpStatusCode.OK)
            }

        shouldThrow<EspnUpstreamException> { client.fetchScoreboard(MALFORMED_DATE) }
        val recovered = client.fetchScoreboard(MALFORMED_DATE)

        recovered.single().competitors.single().name shouldBe "Rory"
        requests.get() shouldBe 2
    }
})
