package com.cwfgw.espn

import com.cwfgw.tournaments.EventZone
import com.cwfgw.tournaments.RoundProgress
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.serializer
import java.time.Instant
import java.time.ZoneId

private const val THURSDAY_TEE_TIME = "Thu Feb 12 13:29:00 PST 2026"
private val THURSDAY_TEE_OFF: Instant = Instant.parse("2026-02-12T18:29:00Z")

/** ESPN's stats for a round, [last] standing where a round not yet begun carries its tee time. */
private fun statistics(last: String): String =
    """{"categories": [{"stats": [{"displayValue": "0"}, {}, {"displayValue": "$last"}]}]}"""

private fun unstarted(
    round: Int,
    lastStatistic: String = THURSDAY_TEE_TIME,
): String = """{"period": $round, "value": 0.0, "statistics": ${statistics(lastStatistic)}}"""

private fun played(
    round: Int,
    holes: Iterable<Int>,
): String {
    val pars = holes.joinToString(",") { """{"period": $it, "value": 4.0, "scoreType": {"displayValue": "E"}}""" }
    return """{"period": $round, "value": 36.0, "linescores": [$pars], "statistics": ${statistics("12")}}"""
}

private fun scoreboard(
    rounds: List<String>,
    period: Int?,
    eventName: String = "AT&T Pebble Beach Pro-Am",
    completed: Boolean = false,
    competitor: String = """"athlete": {"displayName": "Solo"}""",
): List<EspnCompetitor> {
    val type = """"type": {"completed": $completed}"""
    val competitionStatus = listOfNotNull(period?.let { """"period": $it""" }, type).joinToString(",")
    return parseScoreboard(
        """
        {
          "events": [{
            "id": "401811932",
            "name": "$eventName",
            "status": {$type},
            "competitions": [{
              "status": {$competitionStatus},
              "competitors": [{
                "id": "1",
                "order": 1,
                "score": "E",
                $competitor,
                "linescores": [${rounds.joinToString(",")}],
                "status": {"type": {"id": "1"}}
              }]
            }]
          }]
        }
        """.trimIndent(),
    ).single().competitors
}

private fun progressOf(
    vararg rounds: String,
    period: Int? = 1,
    completed: Boolean = false,
): RoundProgress? = scoreboard(rounds = rounds.toList(), period = period, completed = completed).single().currentRound

class EspnCurrentRoundSpec : FunSpec({
    test("a winter tee time is Eastern standard time, whatever zone ESPN writes beside it") {
        parseTeeTime("Thu Feb 12 13:29:00 PST 2026") shouldBe Instant.parse("2026-02-12T18:29:00Z")
        parseTeeTime("Thu Feb 12 13:29:00 GMT 2026") shouldBe Instant.parse("2026-02-12T18:29:00Z")
    }

    test("a summer tee time is Eastern daylight time, whatever zone ESPN writes beside it") {
        parseTeeTime("Thu Aug 13 09:30:00 PDT 2026") shouldBe Instant.parse("2026-08-13T13:30:00Z")
        parseTeeTime("Sun Aug 2 09:30:00 EST 2026") shouldBe Instant.parse("2026-08-02T13:30:00Z")
    }

    test("a statistic that is no date and time is no tee time") {
        val noDate = listOf("", "0", "0.0", "12", "-", "Thu Feb 12 2026")
        val impossibleDate = listOf("Thu Foo 12 13:29:00 PST 2026", "Thu Feb 12 25:29:00 PST 2026")

        (noDate + impossibleDate).forEach { text -> withClue(text) { parseTeeTime(text).shouldBeNull() } }
    }

    test("a golfer who has not started the current round has its tee time, in the event's zone") {
        val expected = RoundProgress.NotStarted(teeTime = THURSDAY_TEE_OFF, zone = EventZone.Pacific)

        progressOf(unstarted(round = 1)) shouldBe expected
        progressOf(played(round = 1, holes = 1..18), unstarted(round = 2), period = 2) shouldBe expected
    }

    test("a partial round counts its holes played, from either tee") {
        progressOf(played(round = 1, holes = 1..7)) shouldBe RoundProgress.Playing.of(holesPlayed = 7)
        progressOf(played(round = 1, holes = 10..12)) shouldBe RoundProgress.Playing.of(holesPlayed = 3)
        progressOf(played(round = 1, holes = (10..18) + (1..8))) shouldBe RoundProgress.Playing.of(holesPlayed = 17)
    }

    test("a count from 1 to 17 is a round under way") {
        listOf(1, 17).forEach { holes -> RoundProgress.Playing.of(holes)?.holesPlayed shouldBe holes }
    }

    test("a round not begun, or with every hole played, is never one under way") {
        listOf(-1, 0, 18, 19).forEach { holes -> withClue(holes) { RoundProgress.Playing.of(holes).shouldBeNull() } }
    }

    test("a round with all eighteen holes played is finished, though the next is already listed") {
        progressOf(played(round = 1, holes = 1..18), """{"period": 2}""") shouldBe RoundProgress.Finished
    }

    test("an unstarted round with a missing statistic, or a count in the tee time's place, has no progress") {
        progressOf("""{"period": 1, "value": 0.0}""").shouldBeNull()
        progressOf("""{"period": 1, "value": 0.0, "statistics": {}}""").shouldBeNull()
        progressOf("""{"period": 1, "value": 0.0, "statistics": {"categories": [{"stats": [{}]}]}}""").shouldBeNull()
        progressOf(unstarted(round = 1, lastStatistic = "0")).shouldBeNull()
    }

    test("a round scored without its holes has no progress, not the tee time it is past") {
        val holeless = """{"period": 1, "value": 34.0, "statistics": ${statistics(THURSDAY_TEE_TIME)}}"""

        progressOf(holeless).shouldBeNull()
    }

    test("a golfer with no entry for the current round has no progress, though an earlier one is finished") {
        progressOf(played(round = 1, holes = 1..18), played(round = 2, holes = 1..18), period = 3).shouldBeNull()
    }

    test("before the first round, the tee time is round one's") {
        progressOf(unstarted(round = 1), period = 0) shouldBe
            RoundProgress.NotStarted(teeTime = THURSDAY_TEE_OFF, zone = EventZone.Pacific)
    }

    test("a playoff leaves every golfer finished with the last round") {
        val rounds = (1..4).map { played(round = it, holes = 1..18) }.toTypedArray()

        progressOf(*rounds, period = 5) shouldBe RoundProgress.Finished
        progressOf(*rounds, played(round = 5, holes = listOf(18)), period = 5) shouldBe RoundProgress.Finished
    }

    test("a completed event shows no tee time for a last round that was called off") {
        val rounds = (1..3).map { played(round = it, holes = 1..18) }.toTypedArray()

        progressOf(*rounds, unstarted(round = 4), period = 4, completed = true).shouldBeNull()
    }

    test("a completed event shows no holes played for a playoff entered under the round that was called off") {
        val rounds = (1..3).map { played(round = it, holes = 1..18) }.toTypedArray()
        val playoff = played(round = 4, holes = listOf(16, 16, 16))

        progressOf(*rounds, playoff, period = 4, completed = true).shouldBeNull()
        progressOf(*rounds, played(round = 4, holes = 1..18), period = 4, completed = true) shouldBe
            RoundProgress.Finished
    }

    test("an event whose status names no round gives no progress") {
        progressOf(played(round = 1, holes = 1..7), period = null).shouldBeNull()
    }

    test("a team entry's partners share the pair's progress") {
        val pair = """"type": "team", "team": {"displayName": "Novak/Griffin"}"""

        val partners = scoreboard(listOf(played(round = 1, holes = 1..7)), period = 1, competitor = pair)

        partners.map { it.name to it.currentRound } shouldBe
            listOf("Novak", "Griffin").map { it to RoundProgress.Playing.of(holesPlayed = 7) }
    }

    test("an event the zone table does not list is shown in Eastern time") {
        val golfer = scoreboard(listOf(unstarted(round = 1)), period = 1, eventName = "Some New Open").single()

        golfer.currentRound shouldBe RoundProgress.NotStarted(teeTime = THURSDAY_TEE_OFF, zone = EventZone.Eastern)
    }

    test("an event's zone is its course's, by name or, for one that moves each year, by ESPN's id") {
        eventZone(espnId = "401811932", name = "AT&T Pebble Beach Pro-Am") shouldBe EventZone.Pacific
        eventZone(espnId = "401811937", name = "THE PLAYERS Championship") shouldBe EventZone.Eastern
        eventZone(espnId = "401811957", name = "The Open") shouldBe EventZone.Britain
        eventZone(espnId = "401916394", name = "U.S. Open") shouldBe EventZone.Pacific
        eventZone(espnId = "401811952", name = "U.S. Open") shouldBe EventZone.Eastern
    }

    test("every zone goes over the wire as an id the zone database knows") {
        serializer<EventZone>().descriptor.elementNames.forEach { id ->
            withClue(id) { (id in ZoneId.getAvailableZoneIds()) shouldBe true }
        }
    }
})
