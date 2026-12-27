/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.presentation.music

import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** How long before it is heard the next track is prepared. */
val NEXT_TRACK_LEAD = 30.seconds

private val FADE_STEP = 40.milliseconds

/** Zero is off. */
val CROSSFADE_OPTIONS = listOf(0, 2, 4, 6, 8, 12).map { it.seconds }

val Duration.crossfadeLabel: String get() = if (this == ZERO) "Off" else "$inWholeSeconds seconds"

/**
 * How long the current track and the one of [next] are heard together when the user has chosen [crossfade].
 * Not at all inside an album, whose tracks often belong together.
 */
fun MusicQueue.findCrossfade(
    next: MusicQueue,
    crossfade: Duration,
): Duration {
    val isAlbum = !isShuffled && current.albumId == next.current.albumId
    // Short tracks are still heard alone for a while. The duration is zero when it isn't known.
    return if (isAlbum) ZERO else minOf(crossfade, current.duration / 3, next.current.duration / 3)
}

/** Keeps the loudness of both together the same, [setVolumes] is called with factors for the old and the new track. */
suspend fun fade(
    duration: Duration,
    timeSource: TimeSource = TimeSource.Monotonic,
    setVolumes: (outgoing: Float, incoming: Float) -> Unit,
) {
    val start = timeSource.markNow()
    while (true) {
        val progress = if (duration > ZERO) (start.elapsedNow() / duration).coerceAtMost(1.0) else 1.0
        if (progress == 1.0) return setVolumes(0f, 1f)
        setVolumes(cos(progress * PI / 2).toFloat(), sin(progress * PI / 2).toFloat())
        delay(FADE_STEP)
    }
}
