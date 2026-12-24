package com.cwfgw.espn

import com.cwfgw.tournaments.ESPN_SCHEDULE_ZONE
import com.cwfgw.tournaments.EventZone
import com.cwfgw.tournaments.RoundProgress
import com.cwfgw.tournaments.RoundScorecard
import io.github.oshai.kotlinlogging.KotlinLogging
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

private val log = KotlinLogging.logger {}

private const val REGULATION_ROUNDS = 4

/** The round an event is on, with what every golfer's [RoundProgress] in it shares. */
internal data class CurrentRound(
    private val period: Int,
    val zone: EventZone,
    val eventCompleted: Boolean,
) {
    /**
     * ESPN's [period] is 0 before the first round and 5 in a playoff, which only the tied golfers have an entry for;
     * the rest of the field finished round 4.
     */
    val number: Int = period.coerceIn(1, REGULATION_ROUNDS)
}

/**
 * A completed event shows only F. ESPN leaves tee times on a last round that was called off, and enters its playoff
 * there as a hole or two played.
 */
internal fun EspnCompetitorJson.progressIn(
    round: CurrentRound,
    scorecards: List<RoundScorecard>,
): RoundProgress? {
    val scorecard = scorecards.firstOrNull { it.round == round.number }
    if (round.eventCompleted) return scorecard?.progress as? RoundProgress.Finished
    if (scorecard != null) return scorecard.progress
    return linescores
        .firstOrNull { it.period == round.number }
        ?.takeUnless { it.hasStrokes }
        ?.teeTime
        ?.let { RoundProgress.NotStarted(teeTime = it, zone = round.zone) }
}

/** True of a round ESPN sent without its holes, whose tee time has passed. */
private val EspnLinescoreJson.hasStrokes: Boolean
    get() = value != null && value > 0

/** The last statistic, which is a count or "0" in place of the date where ESPN has no tee time. */
private val EspnLinescoreJson.teeTime: Instant?
    get() {
        val roundStats = statistics?.categories.orEmpty().flatMap(EspnStatCategoryJson::stats)
        return roundStats.lastOrNull()?.displayValue?.let(::parseTeeTime)
    }

private val TEE_TIME_TEXT = Regex("""\w{3} (\w{3} \d{1,2} \d{2}:\d{2}:\d{2}) \S+ (\d{4})""")
private val TEE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d HH:mm:ss yyyy", Locale.US)

/**
 * Reads "Thu Feb 12 13:29:00 PST 2026" as 1:29 PM Eastern. ESPN's clock is Eastern whatever zone it writes beside it,
 * so the label is dropped, never parsed.
 */
internal fun parseTeeTime(text: String): Instant? {
    val (monthToSecond, year) = TEE_TIME_TEXT.matchEntire(text)?.destructured ?: return null
    return try {
        LocalDateTime.parse("$monthToSecond $year", TEE_TIME_FORMAT).atZone(ESPN_SCHEDULE_ZONE).toInstant()
    } catch (e: DateTimeParseException) {
        // Null rather than a throw: one bad tee time would otherwise refuse the whole scoreboard.
        log.warn(e) { "ESPN sent an unparseable tee time" }
        null
    }
}
