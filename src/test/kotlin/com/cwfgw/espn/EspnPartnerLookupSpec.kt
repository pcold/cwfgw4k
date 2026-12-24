package com.cwfgw.espn

import com.cwfgw.testing.CoreFault
import com.cwfgw.testing.RecordedZurich
import com.cwfgw.testing.ZURICH_CORE_REQUESTS
import com.cwfgw.testing.ZURICH_DATE
import com.cwfgw.testing.ZURICH_TEAM_COUNT
import com.cwfgw.testing.rosterPath
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.awaitCancellation
import java.net.ConnectException
import kotlin.time.Duration.Companion.milliseconds

private const val PARRY_BROWN = "132547"
private const val CLANTON_BROWN = "132544"
private const val FITZPATRICKS = "132535"
private const val YU_KIM = "132528"
private const val PALMER_KIM = "132543"

private val CORE_OUTAGES: Map<String, CoreFault> =
    mapOf(
        "cannot be reached" to { throw ConnectException("Connection refused") },
        "answers 403" to { respondError(HttpStatusCode.Forbidden) },
        "sends a malformed body" to { respond("<html>") },
        "lists nobody" to { respond("""{"items": []}""") },
    )

class EspnPartnerLookupSpec : FunSpec({

    test("every partner of the recorded field carries its own athlete's id and full name") {
        val zurich = RecordedZurich()

        val event = zurich.fetch()

        event.isTeamEvent shouldBe true
        event.competitors shouldHaveSize 2 * ZURICH_TEAM_COUNT
        event.competitors.filter { it.hasSyntheticId }.shouldBeEmpty()
        event.competitors.groupBy({ checkNotNull(it.pairKey) }, { EspnAthlete(it.espnId, it.name) })
            .mapValues { (_, athletes) -> athletes.toSet() } shouldBe zurich.athletesByPairKey
    }

    test("a partner keeps the slot its surname names, though ESPN lists many rosters the other way round") {
        val event = RecordedZurich().fetch()

        event.slots(PARRY_BROWN) shouldBe listOf("John Parry", "Daniel Brown")
        event.slots(CLANTON_BROWN) shouldBe listOf("Luke Clanton", "Blades Brown")
        event.slots(YU_KIM) shouldBe listOf("Kevin Yu", "Tom Kim")
        event.slots(PALMER_KIM) shouldBe listOf("Ryan Palmer", "Chan Kim")
        event.slots(FITZPATRICKS) shouldBe listOf("Matt Fitzpatrick", "Alex Fitzpatrick")
    }

    test("partners share their team's position and score once identified") {
        val event = RecordedZurich().fetch()

        event.competitors.groupBy { it.pairKey }.forEach { (pairKey, partners) ->
            withClue(pairKey) { partners.map { it.position to it.scoreToPar }.distinct() shouldHaveSize 1 }
        }
    }

    test("a second load of the event asks the core API for nothing") {
        val zurich = RecordedZurich()
        val first = zurich.fetch()
        zurich.coreRequests shouldHaveSize ZURICH_CORE_REQUESTS

        val second = zurich.fetch(date = ZURICH_DATE.plusDays(1))

        second shouldBe first
        zurich.coreRequests shouldHaveSize ZURICH_CORE_REQUESTS
    }

    CORE_OUTAGES.forEach { (outage, fault) ->
        test("when the core API $outage, the event still loads with every partner on its surname row") {
            val zurich = RecordedZurich(fault)

            val event = zurich.fetch()

            event.competitors shouldHaveSize 2 * ZURICH_TEAM_COUNT
            event.competitors.filterNot { it.hasSyntheticId }.shouldBeEmpty()
            event.slots(YU_KIM) shouldBe listOf("Yu", "Kim")
            zurich.coreRequests.filter { it.endsWith("/roster") }.shouldBeEmpty()
        }
    }

    test("partners are identified on the first load after the core API recovers") {
        val zurich = RecordedZurich(fault = { respondError(HttpStatusCode.ServiceUnavailable) })
        zurich.fetch()

        zurich.fault = { null }

        zurich.fetch(date = ZURICH_DATE.plusDays(1)).competitors.filter { it.hasSyntheticId }.shouldBeEmpty()
    }

    test("a roster that fails once is asked for again within the same load") {
        val zurich = RecordedZurich()
        zurich.fault = { path ->
            val isFirstAsk = path == rosterPath(YU_KIM) && zurich.coreRequests.count { it == path } == 1
            if (isFirstAsk) respondError(HttpStatusCode.BadGateway) else null
        }

        zurich.fetch().slots(YU_KIM) shouldBe listOf("Kevin Yu", "Tom Kim")
    }

    listOf(
        "fails" to null,
        "names one partner" to """{"entries": [{"playerId": 1}]}""",
        "is malformed" to """{"entries": "none"}""",
    ).forEach { (problem, body) ->
        test("a team whose roster $problem falls back alone, and is the only one asked for again") {
            val zurich = RecordedZurich()
            zurich.fault = { path ->
                when {
                    path == "/athletes/1" -> respond("""{"id": "1", "fullName": "Kevin Yu"}""")
                    path != rosterPath(YU_KIM) -> null
                    body == null -> respondError(HttpStatusCode.NotFound)
                    else -> respond(body)
                }
            }

            val event = zurich.fetch()

            event.competitors.filter { it.hasSyntheticId }.map { it.name } shouldBe listOf("Yu", "Kim")
            zurich.coreRequests.clear()
            zurich.fetch(date = ZURICH_DATE.plusDays(1))
            zurich.coreRequests.filter { it.endsWith("/roster") }.distinct() shouldBe listOf(rosterPath(YU_KIM))
        }
    }

    test("a core API that hangs costs the lookup its budget and no more") {
        val hanging = HttpClient(MockEngine { awaitCancellation() })
        val event = RecordedZurich(fault = { respondError(HttpStatusCode.ServiceUnavailable) }).fetch()

        val lookup = EspnPartnerLookup(hanging, "https://core.test", budget = 50.milliseconds)

        lookup.identifyPartners(event) shouldBe event
    }
})

private fun EspnTournament.slots(teamId: String): List<String> =
    competitors.filter { it.pairKey == "team:$teamId" }.sortedBy { it.overrideKey }.map { it.name }
