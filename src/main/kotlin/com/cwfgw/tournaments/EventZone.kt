package com.cwfgw.tournaments

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Where an event is played. Each serial name is an IANA zone id, which the UI hands to `Intl` as it stands. */
@Serializable
enum class EventZone {
    /** Also the zone of an event whose own is unknown. */
    @SerialName("America/New_York")
    Eastern,

    /** @see EventZone */
    @SerialName("America/Chicago")
    Central,

    /** @see EventZone */
    @SerialName("America/Denver")
    Mountain,

    /** Apart from [Mountain] because Arizona keeps no daylight time. */
    @SerialName("America/Phoenix")
    Arizona,

    /** @see EventZone */
    @SerialName("America/Los_Angeles")
    Pacific,

    /** @see EventZone */
    @SerialName("Pacific/Honolulu")
    Hawaii,

    /** Puerto Rico and the Dominican Republic: Atlantic all year, unlike [Bermuda]. */
    @SerialName("America/Puerto_Rico")
    Caribbean,

    /** @see EventZone */
    @SerialName("Atlantic/Bermuda")
    Bermuda,

    /** Mexico dropped daylight time, so not [Mountain]. */
    @SerialName("America/Mazatlan")
    LosCabos,

    /** Mexico dropped daylight time, so not [Central]. */
    @SerialName("America/Bahia_Banderas")
    NuevoVallarta,

    /** @see EventZone */
    @SerialName("Europe/London")
    Britain,

    /** @see EventZone */
    @SerialName("Asia/Tokyo")
    Japan,
}
