package com.cwfgw.tournaments

import com.cwfgw.cache.RequestCache
import com.cwfgw.db.Transactor
import com.cwfgw.espn.EspnSupport
import com.cwfgw.scoring.ScoringRepository
import com.cwfgw.scoring.ScoringSupport

/** @see com.cwfgw.AppServices.from */
internal class TournamentsSupport private constructor(
    val tournamentService: TournamentService,
    val tournamentOpsService: TournamentOpsService,
    requestCache: RequestCache,
) {
    val autoFinalizer = AutoFinalizer(tournamentOpsService, requestCache)

    companion object {
        fun from(
            tournamentRepository: TournamentRepository,
            scoringRepository: ScoringRepository,
            scoring: ScoringSupport,
            espn: EspnSupport,
            transactor: Transactor,
            requestCache: RequestCache,
        ): TournamentsSupport =
            TournamentsSupport(
                tournamentService = TournamentService(tournamentRepository, transactor),
                tournamentOpsService =
                    TournamentOpsService(
                        tournamentRepository = tournamentRepository,
                        scoringService = scoring.scoringService,
                        scoringRepository = scoringRepository,
                        espnService = espn.espnService,
                        tx = transactor,
                    ),
                requestCache = requestCache,
            )
    }
}
