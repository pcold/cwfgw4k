package com.cwfgw.tournaments

import com.cwfgw.espn.EspnImportWarnings
import com.cwfgw.espn.UnmatchedCompetitor
import com.cwfgw.seasons.SeasonId
import com.cwfgw.testing.apiTest
import com.cwfgw.testing.authenticatedApiTest
import com.cwfgw.testing.noopTransactionContext
import com.cwfgw.testing.regularUserApiTest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private val SEASON_ID = SeasonId(UUID.fromString("00000000-0000-0000-0000-000000000aa1"))
private const val WARNINGS_PATH = "/api/v1/tournaments/import-warnings"

private fun finalized(
    name: String,
    startDate: String,
): Tournament =
    Tournament(
        id = TournamentId(UUID.randomUUID()),
        pgaTournamentId = null,
        name = name,
        seasonId = SEASON_ID,
        startDate = LocalDate.parse(startDate),
        endDate = LocalDate.parse(startDate).plusDays(3),
        courseName = null,
        status = TournamentStatus.Completed,
        purseAmount = null,
        payoutMultiplier = BigDecimal("1.0000"),
        week = null,
        isTeamEvent = false,
        createdAt = Instant.parse("2026-04-01T00:00:00Z"),
    )

private fun warningsOf(tournament: Tournament): EspnImportWarnings =
    EspnImportWarnings(
        tournamentId = tournament.id,
        tournamentName = tournament.name,
        rosteredSurnameTwins = emptyList(),
        createdGolfers = emptyList(),
        unmatchedCompetitors = listOf(UnmatchedCompetitor(espnCompetitorId = "5502", name = "Tom Kim")),
        contestedCompetitors = emptyList(),
    )

class TournamentImportWarningsRoutesSpec : FunSpec({

    test("GET /api/v1/tournaments/import-warnings lists every finalized tournament's, newest first") {
        val sony = finalized("Sony Open", "2026-01-15")
        val masters = finalized("The Masters", "2026-04-09")
        val importedNothing = finalized("Corales Puntacana", "2026-04-09")
        val tournaments = FakeTournamentRepository(initial = listOf(sony, masters, importedNothing))
        with(noopTransactionContext) {
            listOf(sony, masters).forEach { tournaments.storeImportWarnings(warningsOf(it)) }
        }

        authenticatedApiTest({ tournamentRepository = tournaments }) { client ->
            val response = client.get("$WARNINGS_PATH?season_id=${SEASON_ID.value}")

            response.status shouldBe HttpStatusCode.OK
            response.body<List<EspnImportWarnings>>() shouldBe
                listOf(warningsOf(masters), warningsOf(sony))
        }
    }

    test("GET /api/v1/tournaments/import-warnings returns 401 without an authenticated session") {
        apiTest { client ->
            client.get("$WARNINGS_PATH?season_id=${SEASON_ID.value}").status shouldBe HttpStatusCode.Unauthorized
        }
    }

    test("GET /api/v1/tournaments/import-warnings returns 403 for a user who is not an admin") {
        regularUserApiTest { client ->
            client.get("$WARNINGS_PATH?season_id=${SEASON_ID.value}").status shouldBe HttpStatusCode.Forbidden
        }
    }

    listOf("", "?season_id=not-a-uuid").forEach { query ->
        test("GET /api/v1/tournaments/import-warnings$query returns 400") {
            authenticatedApiTest { client ->
                client.get("$WARNINGS_PATH$query").status shouldBe HttpStatusCode.BadRequest
            }
        }
    }
})
