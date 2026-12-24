package com.cwfgw.espn

import com.cwfgw.testing.CoreFault
import com.cwfgw.testing.RecordedZurich
import com.cwfgw.testing.ZURICH_CORE_REQUESTS
import com.cwfgw.testing.ZURICH_DATE
import com.cwfgw.testing.ZURICH_TEAM_COUNT
import com.cwfgw.testing.rosterPath
import com.github.benmanes.caffeine.cache.Ticker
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
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds

private const val PARRY_BROWN = "132547"
private const val CLANTON_BROWN = "132544"
private const val FITZPATRICKS = "132535"
private const val YU_KIM = "132528"
private const val PALMER_KIM = "132543"

private val CORE_OUTAGES: Map<String, CoreFault> =
    mapOf(
        "cannot be reached" to { throw ConnectException("Connection refused") },
        // What the production engine throws for a body cut short: neither an IOException nor any type of ktor's.
        "is cut off mid-body" to { error("Content-Length mismatch: expected 190 bytes, but received 10 bytes") },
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
        "names one partner twice" to """{"entries": [{"playerId": 1}, {"playerId": 1}]}""",
        "names a partner without an id" to """{"entries": [{"playerId": 1}, {"playerId": 2}]}""",
        "is malformed" to """{"entries": "none"}""",
    ).forEach { (problem, body) ->
        test("a team whose roster $problem falls back alone, and is the only one asked for again") {
            val zurich = RecordedZurich()
            zurich.fault = { path ->
                when {
                    path == "/athletes/1" -> respond("""{"id": "1", "fullName": "Kevin Yu"}""")
                    path == "/athletes/2" -> respond("""{"id": "", "fullName": "Tom Kim"}""")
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

    test("a roster outranks a team name ESPN left over from an earlier pairing") {
        // The 2025 Zurich listed Thorbjornsen and Vilips, who finished T4, as "Alexander/Yuan".
        val zurich = RecordedZurich()
        zurich.fault = { path ->
            when (path) {
                rosterPath(YU_KIM) -> respond("""{"entries": [{"playerId": 1}, {"playerId": 2}]}""")
                "/athletes/1" -> respond("""{"id": "1", "fullName": "Michael Thorbjornsen"}""")
                "/athletes/2" -> respond("""{"id": "2", "fullName": "Karl Vilips"}""")
                else -> null
            }
        }

        zurich.fetch().slots(YU_KIM) shouldBe listOf("Michael Thorbjornsen", "Karl Vilips")
    }

    test("a cached pairing is asked for again once it expires, so a partner replaced before play is picked up") {
        val nanos = AtomicLong(0)
        val replacement = AtomicReference("Tom Kim")
        val core =
            MockEngine { request ->
                when (request.url.encodedPath.substringAfterLast('/')) {
                    "competitors" -> respond("""{"items": [{"id": "$YU_KIM"}]}""")
                    "roster" -> respond("""{"entries": [{"playerId": 1}, {"playerId": 2}]}""")
                    "1" -> respond("""{"id": "1", "fullName": "Kevin Yu"}""")
                    else -> respond("""{"id": "2", "fullName": "${replacement.get()}"}""")
                }
            }
        val lookup = EspnPartnerLookup(HttpClient(core), "https://core.test", ticker = Ticker(nanos::get))
        val event = RecordedZurich(fault = { respondError(HttpStatusCode.ServiceUnavailable) }).fetch()
        lookup.identifyPartners(event).slots(YU_KIM) shouldBe listOf("Kevin Yu", "Tom Kim")
        replacement.set("Tom Hoge")

        nanos.set(PARTNER_CACHE_TTL.inWholeNanoseconds - 1)
        lookup.identifyPartners(event).slots(YU_KIM) shouldBe listOf("Kevin Yu", "Tom Kim")
        nanos.set(PARTNER_CACHE_TTL.inWholeNanoseconds + 1)
        lookup.identifyPartners(event).slots(YU_KIM) shouldBe listOf("Kevin Yu", "Tom Hoge")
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
