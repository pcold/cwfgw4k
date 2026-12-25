package com.cwfgw.espn

import com.cwfgw.testing.LeaderboardFault
import com.cwfgw.testing.RecordedZurich
import com.cwfgw.testing.ZURICH_DATE
import com.cwfgw.testing.ZURICH_ESPN_ID
import com.cwfgw.testing.ZURICH_TEAM_COUNT
import com.cwfgw.testing.rosterOf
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import java.net.ConnectException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private const val PARRY_BROWN = "132547"
private const val CLANTON_BROWN = "132544"
private const val FITZPATRICKS = "132535"
private const val YU_KIM = "132528"
private const val PALMER_KIM = "132543"

private val KEVIN_YU = EspnAthlete(espnId = "1", name = "Kevin Yu")
private val TOM_KIM = EspnAthlete(espnId = "2", name = "Tom Kim")
private val TOM_HOGE = EspnAthlete(espnId = "3", name = "Tom Hoge")

private val LEADERBOARD_OUTAGES: Map<String, LeaderboardFault> =
    mapOf(
        "cannot be reached" to { throw ConnectException("Connection refused") },
        // What the production engine throws for a body cut short: neither an IOException nor any type of ktor's.
        "is cut off mid-body" to { error("Content-Length mismatch: expected 190 bytes, but received 10 bytes") },
        "answers 403" to { respondError(HttpStatusCode.Forbidden) },
        "sends a malformed body" to { respond("<html>") },
        "lists no event" to { respond("""{"events": []}""") },
        "answers with another event" to { respond(RecordedZurich().leaderboardWith(eventId = "401811944")) },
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

    test("the first load of the event makes one leaderboard request, and a second makes none") {
        val zurich = RecordedZurich()
        val first = zurich.fetch()
        zurich.leaderboardRequests.map { it.parameters["event"] } shouldBe listOf(ZURICH_ESPN_ID)

        val second = zurich.fetch(date = ZURICH_DATE.plusDays(1))

        second shouldBe first
        zurich.leaderboardRequests shouldHaveSize 1
    }

    LEADERBOARD_OUTAGES.forEach { (outage, fault) ->
        test("when the leaderboard $outage, the event loads on its surname rows and the next load does not ask again") {
            val zurich = RecordedZurich(fault)

            val event = zurich.fetch()
            zurich.fetch(date = ZURICH_DATE.plusDays(1)) shouldBe event

            event.competitors shouldHaveSize 2 * ZURICH_TEAM_COUNT
            event.competitors.filterNot { it.hasSyntheticId }.shouldBeEmpty()
            event.slots(YU_KIM) shouldBe listOf("Yu", "Kim")
            zurich.leaderboardRequests shouldHaveSize 1
        }
    }

    listOf(
        "is empty" to "[]",
        "names one partner" to rosterOf(KEVIN_YU),
        "names one partner twice" to rosterOf(KEVIN_YU, KEVIN_YU),
        "names a partner without an id" to rosterOf(KEVIN_YU, TOM_KIM.copy(espnId = "")),
        "has an entry without its athlete" to """[{"playerId": 1}, {"playerId": 2}]""",
        "has a null athlete" to """[{"athlete": null}, {"athlete": null}]""",
        "is null" to "null",
    ).forEach { (problem, roster) ->
        test("a team whose roster $problem falls back alone") {
            val zurich = RecordedZurich()
            zurich.fault = { respond(zurich.leaderboardWith(mapOf(YU_KIM to roster))) }

            zurich.fetch().competitors.filter { it.hasSyntheticId }.map { it.name } shouldBe listOf("Yu", "Kim")
        }
    }

    test("a roster outranks a team name ESPN left over from an earlier pairing") {
        // The 2025 Zurich listed Thorbjornsen and Vilips, who finished T4, as "Alexander/Yuan".
        val finishers = rosterOf(EspnAthlete("1", "Michael Thorbjornsen"), EspnAthlete("2", "Karl Vilips"))
        val zurich = RecordedZurich()
        zurich.fault = { respond(zurich.leaderboardWith(mapOf(YU_KIM to finishers))) }

        zurich.fetch().slots(YU_KIM) shouldBe listOf("Michael Thorbjornsen", "Karl Vilips")
    }

    test("cached partners are asked for again after a day, so a partner replaced before play is picked up") {
        val lookup = TimedLookup(rosterOf(KEVIN_YU, TOM_KIM))
        lookup.slots() shouldBe listOf("Kevin Yu", "Tom Kim")
        lookup.roster.set(rosterOf(KEVIN_YU, TOM_HOGE))

        lookup.clock += PARTNER_CACHE_TTL - 1.seconds
        lookup.slots() shouldBe listOf("Kevin Yu", "Tom Kim")
        lookup.clock += 2.seconds
        lookup.slots() shouldBe listOf("Kevin Yu", "Tom Hoge")
    }

    listOf(
        "a leaderboard that is down" to null,
        "an incomplete roster" to rosterOf(KEVIN_YU),
    ).forEach { (gap, roster) ->
        test("$gap is asked for again once the retry delay has passed, and not before") {
            val lookup = TimedLookup(roster)
            lookup.slots() shouldBe listOf("Yu", "Kim")
            lookup.roster.set(rosterOf(KEVIN_YU, TOM_KIM))

            lookup.clock += PARTNER_RETRY_DELAY - 1.seconds
            lookup.slots() shouldBe listOf("Yu", "Kim")
            lookup.requests.get() shouldBe 1
            lookup.clock += 2.seconds
            lookup.slots() shouldBe listOf("Kevin Yu", "Tom Kim")
        }

        test("$gap when the day is up leaves the partners already known, and is asked for again after the delay") {
            val lookup = TimedLookup(rosterOf(KEVIN_YU, TOM_KIM))
            lookup.slots()
            lookup.roster.set(roster)

            lookup.clock += PARTNER_CACHE_TTL + 1.seconds
            repeat(2) { lookup.slots() shouldBe listOf("Kevin Yu", "Tom Kim") }
            lookup.requests.get() shouldBe 2
            lookup.roster.set(rosterOf(KEVIN_YU, TOM_HOGE))
            lookup.clock += PARTNER_RETRY_DELAY + 1.seconds
            lookup.slots() shouldBe listOf("Kevin Yu", "Tom Hoge")
        }
    }

    test("a team ESPN renames is looked up at once, though the day is not up") {
        val lookup = TimedLookup(rosterOf(KEVIN_YU, TOM_KIM))
        lookup.slots()
        lookup.roster.set(rosterOf(KEVIN_YU, TOM_HOGE))

        lookup.slots(surnames = listOf("Yu", "Hoge")) shouldBe listOf("Kevin Yu", "Tom Hoge")
    }

    test("loads of one event that overlap share one request, so neither can undo what the other found") {
        val requests = AtomicInteger()
        val answer = CompletableDeferred<Unit>()
        val slow =
            MockEngine {
                requests.incrementAndGet()
                answer.await()
                respond(RecordedZurich().leaderboardWith())
            }
        val event = surnameOnlyZurich()
        val lookup = EspnPartnerLookup(HttpClient(slow), "https://leaderboard.test")

        val loads = List(2) { async(start = CoroutineStart.UNDISPATCHED) { lookup.identifyPartners(event) } }
        answer.complete(Unit)

        loads.awaitAll().forEach { it.slots(YU_KIM) shouldBe listOf("Kevin Yu", "Tom Kim") }
        requests.get() shouldBe 1
    }

    test("a lookup that hangs for one event does not hold up another event's") {
        val oneEventHangs =
            MockEngine { request ->
                if (request.url.parameters["event"] != ZURICH_ESPN_ID) awaitCancellation()
                respond(RecordedZurich().leaderboardWith())
            }
        val event = surnameOnlyZurich()
        val lookup = EspnPartnerLookup(HttpClient(oneEventHangs), "https://leaderboard.test")

        val hanging =
            async(start = CoroutineStart.UNDISPATCHED) { lookup.identifyPartners(event.copy(espnId = "401811944")) }
        lookup.identifyPartners(event).slots(YU_KIM) shouldBe listOf("Kevin Yu", "Tom Kim")

        hanging.isActive shouldBe true
        hanging.cancel()
    }

    test("a leaderboard that hangs costs one load the timeout and the next load nothing") {
        val requests = AtomicInteger()
        val hanging =
            MockEngine {
                requests.incrementAndGet()
                awaitCancellation()
            }
        val event = surnameOnlyZurich()
        val lookup = EspnPartnerLookup(HttpClient(hanging), "https://leaderboard.test", timeout = 50.milliseconds)

        repeat(2) { lookup.identifyPartners(event) shouldBe event }

        requests.get() shouldBe 1
    }
})

/** The Yu/Kim team alone, over a clock the test moves. A null [roster] is a leaderboard that is down. */
private class TimedLookup(initialRoster: String?) {
    val roster = AtomicReference(initialRoster)
    val requests = AtomicInteger()
    val clock = TestTimeSource()
    private val engine =
        MockEngine {
            requests.incrementAndGet()
            when (val answer = roster.get()) {
                null -> respondError(HttpStatusCode.ServiceUnavailable)
                else -> respond(RecordedZurich().leaderboardWith(mapOf(YU_KIM to answer)))
            }
        }
    private val lookup = EspnPartnerLookup(HttpClient(engine), "https://leaderboard.test", timeSource = clock)

    suspend fun slots(surnames: List<String> = listOf("Yu", "Kim")): List<String> {
        val event = surnameOnlyZurich()
        val rows = event.competitors.filter { it.pairKey == "team:$YU_KIM" }
        val team = rows.zip(surnames) { row, surname -> row.copy(name = surname) }
        return lookup.identifyPartners(event.copy(competitors = team)).slots(YU_KIM)
    }
}

private suspend fun surnameOnlyZurich(): EspnTournament =
    RecordedZurich(fault = { respondError(HttpStatusCode.ServiceUnavailable) }).fetch()

private fun EspnTournament.slots(teamId: String): List<String> =
    competitors.filter { it.pairKey == "team:$teamId" }.sortedBy { it.overrideKey }.map { it.name }
