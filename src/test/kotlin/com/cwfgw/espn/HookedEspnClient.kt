package com.cwfgw.espn

import java.time.LocalDate

/** [duringFetch] runs where a finalize has read its tournament and holds no transaction. */
class HookedEspnClient(
    private val delegate: EspnClient,
    private val duringFetch: suspend () -> Unit,
) : EspnClient by delegate {
    override suspend fun fetchScoreboard(date: LocalDate): List<EspnTournament> {
        duringFetch()
        return delegate.fetchScoreboard(date)
    }
}
