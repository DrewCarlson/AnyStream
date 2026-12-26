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
package anystream.ui.music

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import anystream.models.api.MusicTrack
import anystream.presentation.music.MusicQueue
import anystream.ui.util.prefersReducedMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** How long the player takes to open or close, in milliseconds. */
private const val SHEET_DURATION = 350

/** How far the player follows the gesture for Back before it is finished. */
private const val BACK_SHARE = 0.2f

/** How much of its way a cover has to be moved to change the track. */
private const val SWIPE_SHARE = 0.3f

/** A faster movement decides by itself, per second. */
internal val FLING = 500.dp

internal val PLAYER_TOOLBAR_HEIGHT = 56.dp
internal val PLAYER_TABS_HEIGHT = 56.dp
internal val PLAYER_MARGIN = 24.dp

private val MAX_COVER_SIZE = 480.dp
private val MIN_COVER_SIZE = 96.dp

internal enum class PlayerTab(
    val label: String,
) {
    UP_NEXT("Up next"),
    LYRICS("Lyrics"),
    RELATED("Related"),
    CHAPTERS("Chapters"),
    SLEEP_TIMER("Sleep timer"),
}

/**
 * Whether something that is pulled up stays open when it is released.
 *
 * @param progress 1 when it is open.
 * @param velocity downwards.
 */
internal fun staysOpen(
    progress: Float,
    velocity: Float,
    fling: Float,
): Boolean =
    when {
        velocity > fling -> false
        velocity < -fling -> true
        else -> progress >= 0.5f
    }

/**
 * Where a cover goes when it is released.
 *
 * @param offset how far it was moved to the right, 1 is the whole way.
 * @return -1 for the next track, 1 for the previous one and 0 for none.
 */
internal fun swipeDirection(
    offset: Float,
    velocity: Float,
    fling: Float,
): Int =
    when {
        offset == 0f -> 0
        abs(velocity) > fling -> if (velocity.sign == offset.sign) offset.sign.toInt() else 0
        abs(offset) >= SWIPE_SHARE -> offset.sign.toInt()
        else -> 0
    }

/** Something that opens upwards and follows the finger. */
@Stable
internal class SlidingPart(
    isOpen: Boolean,
) {
    /** Where it goes, even while it is still on its way. */
    var isOpen by mutableStateOf(isOpen)

    /** Changes with every frame of a movement, so only layouts and drawing should read it. */
    var progress by mutableFloatStateOf(if (isOpen) 1f else 0f)
        private set
    private var isHeld by mutableStateOf(false)

    fun hold() {
        isHeld = true
    }

    /** @param share of the whole way, downwards. */
    fun dragBy(share: Float) {
        progress = (progress - share).coerceIn(0f, 1f)
    }

    fun release(
        velocity: Float,
        fling: Float,
    ) {
        isOpen = staysOpen(progress, velocity, fling)
        isHeld = false
    }

    fun onBackProgress(share: Float) {
        isHeld = true
        progress = 1 - BACK_SHARE * share
    }

    /** @param isDone false when the user has changed their mind. */
    fun onBack(isDone: Boolean) {
        if (isDone) isOpen = false
        isHeld = false
    }

    fun reset() {
        isOpen = false
        isHeld = false
        progress = 0f
    }

    /** Moves to where it belongs whenever nobody holds it. */
    @Composable
    fun SettleEffect() {
        val isReduced = prefersReducedMotion()
        LaunchedEffect(isOpen, isHeld, isReduced) {
            if (isHeld) return@LaunchedEffect
            animate(progress, if (isOpen) 1f else 0f, animationSpec = if (isReduced) snap() else tween(SHEET_DURATION)) { value, _ ->
                progress = value
            }
        }
    }
}

/** The player of phones and tablets, which grows out of the bar. */
@Stable
internal class MusicSheetState(
    isOpen: Boolean = false,
    isPanelOpen: Boolean = false,
    tab: PlayerTab = PlayerTab.UP_NEXT,
) {
    val player = SlidingPart(isOpen)

    /** What the tabs show, above the player. */
    val panel = SlidingPart(isPanelOpen)
    var tab by mutableStateOf(tab)
        private set

    /** Null until the bar has its place. */
    var bar: Rect? by mutableStateOf(null)
        private set

    /** Of what covers the whole window. */
    var window: LayoutCoordinates? = null

    fun placeBar(coordinates: LayoutCoordinates) {
        val window = window?.takeIf { it.isAttached } ?: return
        if (coordinates.isAttached) bar = window.localBoundingBoxOf(coordinates, clipBounds = false)
    }

    fun open() {
        player.isOpen = true
    }

    fun openTab(tab: PlayerTab) {
        select(tab)
        panel.isOpen = true
    }

    fun select(tab: PlayerTab) {
        this.tab = tab
    }

    fun close() {
        panel.isOpen = false
        player.isOpen = false
    }

    /** The next music starts in the bar again. */
    fun reset() {
        player.reset()
        panel.reset()
        bar = null
    }

    companion object {
        val Saver = listSaver<MusicSheetState, Any>(
            save = { listOf(it.player.isOpen, it.panel.isOpen, it.tab.name) },
            restore = { (isOpen, isPanelOpen, tab) ->
                MusicSheetState(isOpen as Boolean, isPanelOpen as Boolean, PlayerTab.valueOf(tab as String))
            },
        )
    }
}

/** @param hasMusic false closes the player. After a restart it can be open, but a book doesn't come back. */
@Composable
internal fun rememberMusicSheetState(hasMusic: Boolean): MusicSheetState {
    val sheet = rememberSaveable(saver = MusicSheetState.Saver) { MusicSheetState() }
    LaunchedEffect(sheet, hasMusic) { if (!hasMusic) sheet.reset() }
    return sheet
}

/** A track and those next to it, which a swipe leads to. */
internal class SwipedTracks(
    queue: MusicQueue,
) {
    val current = queue.current

    // A queue with one track that repeats has nowhere to go.
    val next = queue.next?.takeIf { it.position != queue.position }?.current
    val previous = queue.previous?.takeIf { it.position != queue.position }?.current

    /** The same track can be on both sides. */
    val all: List<MusicTrack> = listOfNotNull(current, previous, next).distinctBy { it.mediaLinkId }

    /** Where [track] is compared to the middle while everything is moved by [offset], from -1 to 1 it can be seen. */
    fun placeOf(
        track: MusicTrack,
        offset: Float,
    ): Float {
        val side = when {
            track.mediaLinkId == current.mediaLinkId -> 0
            offset < 0 -> if (track.mediaLinkId == next?.mediaLinkId) 1 else -1
            else -> if (track.mediaLinkId == previous?.mediaLinkId) -1 else 1
        }
        return side + offset
    }
}

/** Moves the cover and title to the side to change the track, in the bar and in the player. */
@Stable
internal class TrackSwipe(
    private val scope: CoroutineScope,
) {
    /** To the right, 1 is the whole way. */
    var offset by mutableFloatStateOf(0f)
        private set

    /** What is still on its way out, while the next track plays already. */
    private var leaving by mutableStateOf<MusicQueue?>(null)
    private var job: Job? = null

    fun shownOf(queue: MusicQueue): MusicQueue = leaving ?: queue

    fun start() {
        job?.cancel()
        if (leaving != null) offset = 0f
        leaving = null
    }

    fun dragBy(
        share: Float,
        tracks: SwipedTracks,
    ) {
        offset = (offset + share).coerceIn(if (tracks.next == null) 0f else -1f, if (tracks.previous == null) 0f else 1f)
    }

    /** @param onPlay gets the place in the [queue]. */
    fun release(
        velocity: Float,
        fling: Float,
        queue: MusicQueue,
        isReduced: Boolean,
        onPlay: (index: Int) -> Unit,
    ) {
        val direction = swipeDirection(offset, velocity, fling)
        val target = when (direction) {
            -1 -> queue.next
            1 -> queue.previous
            else -> null
        }
        if (target != null) {
            leaving = queue
            onPlay(target.position)
        }
        job = scope.launch {
            val end = if (target == null) 0f else direction.toFloat()
            animate(offset, end, animationSpec = if (isReduced) snap() else spring()) { value, _ ->
                offset = value
            }
            leaving = null
            offset = 0f
        }
    }
}

/**
 * Where the cover is in the open player.
 *
 * @param isAside next to the buttons, for windows that are wider than high.
 */
internal data class CoverPlace(
    val left: Dp,
    val top: Dp,
    val size: Dp,
    val isAside: Boolean,
)

/** What the system covers of the window. */
internal data class PlayerInsets(
    val left: Dp = 0.dp,
    val top: Dp = 0.dp,
    val right: Dp = 0.dp,
    val bottom: Dp = 0.dp,
)

/** @param controlsHeight of what is below the cover, or next to it. */
internal fun placeCover(
    window: DpSize,
    insets: PlayerInsets,
    controlsHeight: Dp,
): CoverPlace {
    val width = window.width - insets.left - insets.right
    val height = window.height - insets.top - insets.bottom - PLAYER_TABS_HEIGHT
    if (window.width > window.height) {
        // The button that closes the player is in the corner.
        val space = width / 2 - PLAYER_TOOLBAR_HEIGHT
        val size = minOf(space, height - 32.dp, MAX_COVER_SIZE).coerceAtLeast(MIN_COVER_SIZE)
        return CoverPlace(
            left = insets.left + PLAYER_TOOLBAR_HEIGHT + ((space - size) / 2).coerceAtLeast(0.dp),
            top = insets.top + ((height - size) / 2).coerceAtLeast(0.dp),
            size = size,
            isAside = true,
        )
    }
    val space = height - PLAYER_TOOLBAR_HEIGHT - PLAYER_MARGIN - controlsHeight
    val size = minOf(width - PLAYER_MARGIN * 2, space, MAX_COVER_SIZE).coerceAtLeast(MIN_COVER_SIZE).coerceAtMost(width)
    // Tablets have more room than phones, where the cover stays close to the top.
    val rest = ((space - size - 96.dp) / 2).coerceAtLeast(0.dp)
    return CoverPlace(
        left = insets.left + (width - size) / 2,
        top = insets.top + PLAYER_TOOLBAR_HEIGHT + PLAYER_MARGIN + rest,
        size = size,
        isAside = false,
    )
}
