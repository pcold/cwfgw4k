package com.cwfgw.tournamentLinks

import com.cwfgw.golfers.Golfer
import com.cwfgw.golfers.GolferId
import com.cwfgw.tournaments.TournamentId
import kotlinx.serialization.Serializable

/**
 * Pins one ESPN row to a golfer where automatic matching finds none or the wrong one. Per tournament, so a wrong
 * link doesn't misroute future ones. A team partner's [espnCompetitorId] is its slot, `team:<id>:<n>`, even when
 * ESPN identified the athlete, so a link holds whether or not the partner lookup worked.
 */
@Serializable
data class TournamentPlayerOverride(
    val tournamentId: TournamentId,
    val espnCompetitorId: String,
    val golferId: GolferId,
)

@Serializable
data class UpsertTournamentPlayerOverrideRequest(
    val espnCompetitorId: String,
    val golferId: GolferId,
)

/** One [name], not two fields: the server splits it as an import splits ESPN's, so the row reads the same. */
@Serializable
data class CreateLinkedGolferRequest(
    val espnCompetitorId: String,
    val name: String,
)

/**
 * Admin-UI view of one ESPN competitor for a tournament. Shows what golfer
 * the override-aware matcher would currently link this competitor to, and
 * whether that link came from an explicit override.
 */
@Serializable
data class TournamentCompetitorView(
    val espnCompetitorId: String,
    val name: String,
    val position: Int,
    val isTeamPartner: Boolean,
    val linkedGolfer: Golfer?,
    val hasOverride: Boolean,
)

/**
 * Top-level admin view: every ESPN competitor for the tournament plus an
 * `isFinalized` flag the UI uses to decide whether to disable link controls.
 */
@Serializable
data class TournamentCompetitorListing(
    val tournamentId: TournamentId,
    val isFinalized: Boolean,
    val competitors: List<TournamentCompetitorView>,
)
