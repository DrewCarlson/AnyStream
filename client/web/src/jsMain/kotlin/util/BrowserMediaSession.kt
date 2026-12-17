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
package anystream.util

import js.objects.unsafeJso
import kotlinx.browser.window
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.DurationUnit.SECONDS

private external class MediaMetadata(
    init: dynamic,
)

/** Tells the browser what is playing, for media keys, headphones and the controls of the system. */
class BrowserMediaSession(
    /** Undefined in older browsers and without https in some. */
    private val session: dynamic = window.navigator.asDynamic().mediaSession,
    /** Before the handler of any action. */
    private val onAction: () -> Unit = {},
) {
    private val actions = mutableSetOf<String>()

    fun setMedia(
        title: String,
        subtitle: String?,
        artworkUrl: String,
    ) {
        claim()
        attempt {
            session.metadata = MediaMetadata(
                unsafeJso<dynamic> {
                    this.title = title
                    artist = subtitle.orEmpty()
                    artwork = arrayOf(unsafeJso<dynamic> { src = artworkUrl })
                },
            )
        }
    }

    /** @param handler gets the details of the browser, the button isn't shown when it is null. */
    fun setHandler(
        action: String,
        handler: ((details: dynamic) -> Unit)?,
    ) {
        if (handler != null) {
            claim()
        } else if (active !== this) {
            return
        }
        attempt {
            // Browsers throw for actions they don't know.
            val listener: ((dynamic) -> Unit)? = handler?.let {
                { details: dynamic ->
                    onAction()
                    it(details)
                }
            }
            session.setActionHandler(action, listener)
            if (handler == null) actions -= action else actions += action
        }
    }

    fun setProgress(
        position: Duration,
        duration: Duration,
        speed: Float,
        isPlaying: Boolean,
    ) = attempt {
        session.playbackState = if (isPlaying) "playing" else "paused"
        if (duration.isPositive() && duration.isFinite()) {
            session.setPositionState(
                unsafeJso<dynamic> {
                    this.duration = duration.toDouble(SECONDS)
                    this.position = position.coerceIn(ZERO, duration).toDouble(SECONDS)
                    playbackRate = speed
                },
            )
        }
    }

    /** @return false when something else is shown meanwhile, which stays. */
    fun clear(): Boolean {
        if (active !== this) return false
        removeHandlers()
        attempt {
            session.metadata = null
            session.playbackState = "none"
            session.setPositionState()
        }
        active = null
        return true
    }

    private fun claim() {
        if (active === this) return
        active?.removeHandlers()
        active = this
    }

    private fun removeHandlers() = actions.toList().forEach { setHandler(it, null) }

    private inline fun attempt(block: () -> Unit) {
        if (session == null) return
        try {
            block()
        } catch (e: Throwable) {
            println("[player] not supported by the media session: ${e.message}")
        }
    }

    private companion object {
        /** The page has only one, which the video and the music share. */
        var active: BrowserMediaSession? = null
    }
}
