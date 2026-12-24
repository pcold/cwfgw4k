package com.cwfgw.espn

import com.cwfgw.tournaments.EventZone

/**
 * Kept by hand because the scoreboard feed names no venue. ESPN's core API does, under an event's
 * `courses[].address`: check a new or moved event there. An event played in Eastern time needs no entry.
 */
private val ZONE_BY_EVENT_NAME: Map<String, EventZone> =
    mapOf(
        "Sony Open in Hawaii" to EventZone.Hawaii,
        "The Sentry" to EventZone.Pacific,
        "The American Express" to EventZone.Pacific,
        "Farmers Insurance Open" to EventZone.Pacific,
        "AT&T Pebble Beach Pro-Am" to EventZone.Pacific,
        "The Genesis Invitational" to EventZone.Pacific,
        "Sompo Championship" to EventZone.Pacific,
        "WM Phoenix Open" to EventZone.Arizona,
        "Bank of Utah Championship" to EventZone.Mountain,
        "Texas Children's Houston Open" to EventZone.Central,
        "Valero Texas Open" to EventZone.Central,
        "Zurich Classic of New Orleans" to EventZone.Central,
        "THE CJ CUP Byron Nelson" to EventZone.Central,
        "Charles Schwab Challenge" to EventZone.Central,
        "John Deere Classic" to EventZone.Central,
        "3M Open" to EventZone.Central,
        "FedEx St. Jude Championship" to EventZone.Central,
        "Austin Championship pres. by Compliance Solutions" to EventZone.Central,
        "Puerto Rico Open" to EventZone.Caribbean,
        "Corales Puntacana Championship" to EventZone.Caribbean,
        "Butterfield Bermuda Championship" to EventZone.Bermuda,
        "World Wide Technology Championship" to EventZone.LosCabos,
        "VidantaWorld Mexico Open" to EventZone.NuevoVallarta,
        "Genesis Scottish Open" to EventZone.Britain,
        "The Open" to EventZone.Britain,
        "Baycurrent Classic" to EventZone.Japan,
    )

/** For an event that moves each year, whose name would carry one year's zone into the next. */
private val ZONE_BY_ESPN_EVENT_ID: Map<String, EventZone> =
    mapOf(
        // 2027 PGA Championship, Frisco
        "401916390" to EventZone.Central,
        // 2027 U.S. Open, Pebble Beach
        "401916394" to EventZone.Pacific,
    )

internal fun eventZone(
    espnId: String,
    name: String,
): EventZone = ZONE_BY_ESPN_EVENT_ID[espnId] ?: ZONE_BY_EVENT_NAME[name] ?: EventZone.Eastern
