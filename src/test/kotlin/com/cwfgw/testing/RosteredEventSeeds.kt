package com.cwfgw.testing

import com.cwfgw.db.WriteTransactionContext
import com.cwfgw.espn.EspnCompetitor
import com.cwfgw.espn.EspnStatus
import com.cwfgw.espn.EspnTournament
import com.cwfgw.golfers.CreateGolferRequest
import com.cwfgw.golfers.GolferRepository
import com.cwfgw.teams.NewRosterEntry
import com.cwfgw.teams.TeamRepository
import com.cwfgw.tournaments.NewTournament
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentRepository

const val EVENT_ESPN_ID: String = "401580999"
const val ROSTERED_WINNER_ESPN_ID: String = "9478"

/** Never seeded as a golfer, so an import creates one: a write a finalize that refuses must not make. */
const val UNSEEN_RUNNER_UP_ESPN_ID: String = "3470"

/** The winner is rostered, so a finalize writes a fantasy score as well as a result. */
context(ctx: WriteTransactionContext)
fun seedRosteredEvent(espnId: String? = EVENT_ESPN_ID): Tournament {
    val event = checkNotNull(TournamentRepository().findById(seedTournament(pgaTournamentId = espnId)))
    val winner =
        GolferRepository().create(
            CreateGolferRequest(pgaPlayerId = ROSTERED_WINNER_ESPN_ID, firstName = "Scottie", lastName = "Scheffler"),
        )
    TeamRepository().addToRoster(seedTeams(event.seasonId).first(), NewRosterEntry(golferId = winner.id))
    return event
}

/** Left upcoming and unlinked, so it holds up [event]'s finalize until a caller completes it. */
context(ctx: WriteTransactionContext)
fun seedWeekBefore(event: Tournament): Tournament =
    TournamentRepository().create(
        NewTournament(
            name = "RBC Heritage",
            seasonId = event.seasonId,
            startDate = event.startDate.minusWeeks(1),
            endDate = event.endDate.minusWeeks(1),
        ),
    )

/** @see seedRosteredEvent */
fun rosteredEventScoreboard(completed: Boolean = true): EspnTournament =
    EspnTournament(
        espnId = EVENT_ESPN_ID,
        name = "Zurich Classic",
        completed = completed,
        competitors =
            listOf(
                finisher(ROSTERED_WINNER_ESPN_ID, "Scottie Scheffler", position = 1),
                finisher(UNSEEN_RUNNER_UP_ESPN_ID, "Rory McIlroy", position = 2),
            ),
        isTeamEvent = false,
    )

private fun finisher(
    espnId: String,
    name: String,
    position: Int,
): EspnCompetitor =
    EspnCompetitor(
        espnId = espnId,
        name = name,
        order = position,
        displayScore = "-12",
        scoreToPar = -12,
        totalStrokes = 276,
        roundScores = listOf(69, 69, 69, 69),
        position = position,
        status = EspnStatus.Active,
        isTeamPartner = false,
        pairKey = null,
    )
