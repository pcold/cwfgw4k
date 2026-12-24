@file:UseSerializers(BigDecimalSerializer::class)

package com.cwfgw.reports

import com.cwfgw.seasons.Season
import com.cwfgw.seasons.SeasonId
import com.cwfgw.serialization.BigDecimalSerializer
import com.cwfgw.teams.Team
import com.cwfgw.teams.TeamId
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.math.BigDecimal

/** A league's finished seasons, newest first, and each owner's sums over exactly those seasons. */
@Serializable
data class LeagueHistory(
    val seasons: List<SeasonHistory>,
    /** Best [OwnerCareer.totalCash] first, then by name. */
    val owners: List<OwnerCareer>,
)

/** [standings] keeps the order of [Rankings.teams]. */
@Serializable
data class SeasonHistory(
    val seasonId: SeasonId,
    val name: String,
    val seasonYear: Int,
    val standings: List<SeasonHistoryTeam>,
)

/** [champion] is true for every team tied for first, and for none in a season where nobody won money. */
@Serializable
data class SeasonHistoryTeam(
    val teamId: TeamId,
    val teamName: String,
    val ownerName: String,
    val subtotal: BigDecimal,
    val sideBets: BigDecimal,
    val totalCash: BigDecimal,
    val champion: Boolean,
)

/**
 * Keyed on the exact `owner_name`, the only thing linking a person's teams across seasons. [seasonsPlayed] and
 * [titles] count seasons, not teams, so two teams in one season add one.
 */
@Serializable
data class OwnerCareer(
    val ownerName: String,
    val seasonsPlayed: Int,
    val titles: Int,
    val subtotal: BigDecimal,
    val sideBets: BigDecimal,
    val totalCash: BigDecimal,
)

internal fun isFinished(tournaments: List<Tournament>): Boolean =
    tournaments.isNotEmpty() && tournaments.all { it.status == TournamentStatus.Completed }

internal fun toSeasonHistory(
    season: Season,
    teams: List<Team>,
    rankings: Rankings,
): SeasonHistory {
    val owners = teams.associate { it.id to it.ownerName }
    val leaders = rankings.standings.filterIsInstance<TeamStanding.Leader>().map { it.teamId }.toSet()
    val standings =
        rankings.teams.map { team ->
            SeasonHistoryTeam(
                teamId = team.teamId,
                teamName = team.teamName,
                ownerName = owners.getValue(team.teamId),
                subtotal = team.subtotal,
                sideBets = team.sideBets,
                totalCash = team.totalCash,
                champion = team.teamId in leaders && team.totalCash.signum() > 0,
            )
        }
    return SeasonHistory(season.id, season.name, season.seasonYear, standings)
}

internal fun toOwnerCareers(seasons: List<SeasonHistory>): List<OwnerCareer> =
    seasons.flatMap { season -> season.standings.groupBy(SeasonHistoryTeam::ownerName).toList() }
        .groupBy({ (ownerName, _) -> ownerName }, { (_, teams) -> teams })
        .map { (ownerName, teamsBySeason) ->
            val teams = teamsBySeason.flatten()
            OwnerCareer(
                ownerName = ownerName,
                seasonsPlayed = teamsBySeason.size,
                titles = teamsBySeason.count { season -> season.any(SeasonHistoryTeam::champion) },
                subtotal = teams.sumOf(SeasonHistoryTeam::subtotal),
                sideBets = teams.sumOf(SeasonHistoryTeam::sideBets),
                totalCash = teams.sumOf(SeasonHistoryTeam::totalCash),
            )
        }
        .sortedWith(compareByDescending(OwnerCareer::totalCash).thenBy(OwnerCareer::ownerName))
