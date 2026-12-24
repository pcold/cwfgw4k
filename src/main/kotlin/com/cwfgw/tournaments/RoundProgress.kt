@file:OptIn(ExperimentalSerializationApi::class)
@file:UseSerializers(InstantSerializer::class)

package com.cwfgw.tournaments

import com.cwfgw.serialization.InstantSerializer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.json.JsonClassDiscriminator
import java.time.Instant

/**
 * Discriminated on the wire by `type`. Null wherever one is carried means there is nothing current to show: no entry
 * for the round, as after a missed cut; neither a hole nor a readable tee time; strokes without their holes; or a round
 * a completed event never finished.
 */
@Serializable
@JsonClassDiscriminator("type")
sealed interface RoundProgress {
    /** [zone] is the event's, not the viewer's. */
    @Serializable
    @SerialName("not_started")
    data class NotStarted(
        val teeTime: Instant,
        val zone: EventZone,
    ) : RoundProgress

    /** [holesPlayed] is a count and not the last hole's number, since a round can begin on the tenth tee. */
    @ConsistentCopyVisibility
    @Serializable
    @SerialName("playing")
    data class Playing private constructor(val holesPlayed: Int) : RoundProgress {
        companion object {
            /** Null for a round not begun, or finished. */
            fun of(holesPlayed: Int): Playing? =
                if (holesPlayed in 1 until HOLES_PER_ROUND) Playing(holesPlayed) else null
        }
    }

    /** @see RoundProgress */
    @Serializable
    @SerialName("finished")
    data object Finished : RoundProgress
}
