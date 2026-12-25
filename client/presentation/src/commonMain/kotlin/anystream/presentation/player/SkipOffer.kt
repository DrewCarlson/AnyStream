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
package anystream.presentation.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.SkipMode
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Later in a part the user has chosen to be there. */
private val START_TIME = 10.seconds

/** Skipping less isn't worth it. */
private val MIN_SKIPPED_TIME = 5.seconds

/** How long it is told that a part was skipped automatically. */
private val NOTICE_TIME = 5.seconds

/** Credits are followed by nothing when less than this remains, like the logo of a studio. */
private val END_TOLERANCE = 10.seconds

private fun MediaMarker.isAtEnd(duration: Duration): Boolean = duration.isPositive() && end >= duration - END_TOLERANCE

/** Where to continue instead of this part. Nobody wants to see the few seconds that are left behind the credits. */
fun MediaMarker.skipTarget(duration: Duration): Duration = if (isAtEnd(duration)) duration else end

val MediaMarker.skipLabel: String get() = "Skip ${type.name.lowercase()}"

val MediaMarker.skippedLabel: String get() = "Skipped ${type.name.lowercase()}"

/** Decides when to offer skipping an intro, recap or credits, create one for every video that is played. */
@Stable
class SkipOffer {
    /** What can be skipped now as long as it lasts, continue at its [skipTarget]. */
    var marker: MediaMarker? by mutableStateOf(null)
        private set

    /** Shows the button for [marker] at its start, which happens only once for each. */
    val reveal = ButtonReveal()

    /** What was just skipped automatically, so that nobody wonders about the jump. */
    var skipped: MediaMarker? by mutableStateOf(null)
        private set
    private var lastSkipped: MediaMarker? = null
    private var revealed: MediaMarker? = null

    /** Those that were already revealed or skipped. */
    private val finished = mutableSetOf<MediaMarker>()

    /**
     * Has to be called with every progress of the player.
     *
     * @param duration zero while it is unknown.
     * @param hasUpNext then [UpNextOffer] takes the place of the credits.
     * @param canSkip false while the player would ignore a new position, nothing is skipped automatically until then.
     * @return what has to be skipped now with [SkipMode.AUTOMATIC], once for each.
     */
    fun update(
        markers: List<MediaMarker>,
        position: Duration,
        duration: Duration,
        hasUpNext: Boolean,
        mode: SkipMode = SkipMode.BUTTON,
        canSkip: Boolean = true,
    ): MediaMarker? {
        if (!duration.isPositive()) {
            // Something is loading, the position isn't real.
            marker = null
            return null
        }
        val notice = lastSkipped?.takeIf { position >= it.end - 1.seconds && position < it.end + NOTICE_TIME }
        // When the user comes back to this position, nothing was skipped.
        if (skipped != null && notice == null) lastSkipped = null
        skipped = notice
        val current = markers
            .filter { it.type != MediaMarkerType.CHAPTER && position >= it.start }
            .filterNot { hasUpNext && it.type == MediaMarkerType.CREDITS && it.isAtEnd(duration) }
            .filter { minOf(it.end, duration) - position >= MIN_SKIPPED_TIME }
            .maxByOrNull { it.start }
            .takeIf { mode != SkipMode.OFF }
        if (current != revealed) {
            revealed = null
            reveal.end()
        }
        val starting = current?.takeIf { position < it.start + START_TIME }
        if (starting != null && starting !in finished) {
            // At its end the video would count as watched, and the next one would start.
            val isSkipped = mode == SkipMode.AUTOMATIC && starting.type != MediaMarkerType.CREDITS && !starting.isAtEnd(duration)
            if (isSkipped && !canSkip) {
                marker = null
                return null
            }
            finished.add(starting)
            if (isSkipped) {
                marker = null
                lastSkipped = starting
                return starting
            }
            revealed = starting
            reveal.start()
        }
        // The player needs a moment until it has skipped it.
        marker = current?.takeUnless { it == starting && it == lastSkipped }
        return null
    }
}
