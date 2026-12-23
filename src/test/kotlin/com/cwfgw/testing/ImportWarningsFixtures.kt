package com.cwfgw.testing

import com.cwfgw.espn.EspnImportWarnings
import com.cwfgw.espn.UnmatchedCompetitor
import com.cwfgw.tournaments.Tournament

fun warningsNaming(
    tournament: Tournament,
    unmatchedName: String = "Tom Kim",
): EspnImportWarnings =
    EspnImportWarnings(
        tournamentId = tournament.id,
        tournamentName = tournament.name,
        rosteredSurnameTwins = emptyList(),
        createdGolfers = emptyList(),
        unmatchedCompetitors = listOf(UnmatchedCompetitor(espnCompetitorId = "5502", name = unmatchedName)),
        contestedCompetitors = emptyList(),
    )
