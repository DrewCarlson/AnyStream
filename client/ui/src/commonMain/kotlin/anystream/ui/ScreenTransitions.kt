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
package anystream.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import anystream.presentation.app.AppUiModel
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.routing.Routes
import anystream.ui.theme.Motion
import anystream.ui.util.prefersReducedMotion
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

private const val PLAYER_KEY = "player"

/** How far a page moves when it opens or closes. */
private val DISTANCE = 32.dp

/** How long the next screen waits until the last one is gone, so that they are never visible through each other. */
private const val SCREEN_DELAY = Motion.QUICK

/** An open screen. It stays the same one while its content changes. */
@Immutable
internal class OpenScreen(
    val key: String,
    /** All that are open in [tab] together with it. */
    val keys: List<String>,
    val tab: Routes,
    /** Videos and web pages can't be drawn into the layer that is recorded for blurring. */
    val isRecordable: Boolean = true,
    /** Whether the list of the settings is beside it. */
    val isBesideList: Boolean = false,
    /** Whether it shows the same as the one that it replaces. */
    val isContinued: Boolean = false,
) {
    val isPlayer: Boolean get() = key == PLAYER_KEY

    override fun equals(other: Any?): Boolean = other is OpenScreen && other.key == key

    override fun hashCode(): Int = key.hashCode()
}

/** The next episode is a new screen, but has to continue in the same player. */
internal fun AppUiModel.openScreen(isBesideList: Boolean = false): OpenScreen =
    OpenScreen(
        key = if (screen is VideoPlayerModel) PLAYER_KEY else screenKeys.last(),
        keys = screenKeys,
        tab = selectedTab,
        isRecordable = screen !is VideoPlayerModel && screen !is BookReaderScreenModel,
        isBesideList = isBesideList,
        isContinued = (screen as? MediaScreenModel.Loaded)?.earlierPictures != null,
    )

internal enum class ScreenChange {
    OPEN,
    CLOSE,

    /** Neither is above the other, like tabs. */
    SWITCH,

    /** The same page with more on it, like that of a title once the server has it. */
    CONTINUE,

    /** Another page of the list beside it, which stays where it is. */
    FADE,
    START_PLAYER,
    END_PLAYER,
    ;

    companion object {
        fun of(
            from: OpenScreen,
            to: OpenScreen,
        ): ScreenChange =
            when {
                to.isPlayer -> START_PLAYER
                from.isPlayer -> END_PLAYER
                from.tab != to.tab -> SWITCH
                from.key in to.keys -> OPEN
                to.key in from.keys -> CLOSE
                from.isBesideList && to.isBesideList -> FADE
                to.isContinued && from.keys.dropLast(1) == to.keys.dropLast(1) -> CONTINUE
                else -> SWITCH
            }
    }
}

private fun ScreenChange.toTransform(distance: Int): ContentTransform {
    fun <T> enter(duration: Int) = tween<T>(duration, delayMillis = SCREEN_DELAY, easing = Motion.Enter)
    val exit = fadeOut(Motion.exit())

    fun slide(direction: Int) =
        ContentTransform(
            targetContentEnter = fadeIn(enter(Motion.SCREEN)) + slideInHorizontally(enter(Motion.SCREEN)) { distance * direction },
            initialContentExit = exit + slideOutHorizontally(Motion.exit()) { -distance * direction / 2 },
            sizeTransform = null,
        )
    return when (this) {
        ScreenChange.OPEN -> {
            slide(1)
        }

        ScreenChange.CLOSE -> {
            slide(-1)
        }

        ScreenChange.SWITCH -> {
            ContentTransform(
                targetContentEnter = fadeIn(enter(Motion.STANDARD)) + scaleIn(enter(Motion.STANDARD), initialScale = 0.985f),
                initialContentExit = exit,
                sizeTransform = null,
            )
        }

        // The old page stays below until the new one covers it.
        ScreenChange.CONTINUE -> {
            val exitAtEnd = fadeOut(tween(durationMillis = 1, delayMillis = Motion.STANDARD))
            ContentTransform(fadeIn(Motion.enter(Motion.STANDARD)), exitAtEnd, targetContentZIndex = 1f, sizeTransform = null)
        }

        ScreenChange.FADE -> {
            ContentTransform(fadeIn(enter(Motion.STANDARD - SCREEN_DELAY)), exit, sizeTransform = null)
        }

        // Not every system can draw a video that is partly transparent, so only the other screen changes.
        ScreenChange.START_PLAYER -> {
            ContentTransform(EnterTransition.None, fadeOut(Motion.exit(Motion.STANDARD)), targetContentZIndex = -1f, sizeTransform = null)
        }

        ScreenChange.END_PLAYER -> {
            ContentTransform(fadeIn(Motion.enter(Motion.SCREEN)), ExitTransition.None, sizeTransform = null)
        }
    }
}

/**
 * Shows [page] of [screen], and what was there before while it leaves. That one keeps the last page it had and can't be used anymore.
 *
 * @param blurSource gets what is shown. It gets the whole transition, as bars would show a single screen where it was a frame ago.
 * @param states keeps what was scrolled and entered, see [rememberScreenStates].
 */
@Suppress("ktlint:compose:content-slot-reused")
@Composable
internal fun <T : Any> ScreenTransitions(
    screen: OpenScreen,
    page: T,
    states: SaveableStateHolder,
    modifier: Modifier = Modifier,
    blurSource: HazeState? = null,
    content: @Composable (page: T, isOpen: Boolean) -> Unit,
) {
    val currentScreen by rememberUpdatedState(screen)
    val currentPage by rememberUpdatedState(page)
    val isReduced = prefersReducedMotion()
    val distance = with(LocalDensity.current) { DISTANCE.roundToPx() }
    val transition = updateTransition(screen, label = "screen")
    val isRecordable = transition.currentState.isRecordable && transition.targetState.isRecordable

    @Composable
    fun Modifier.recordedIf(isRecorded: Boolean): Modifier = if (blurSource != null && isRecorded) hazeSource(blurSource) else this

    transition.AnimatedContent(
        contentKey = OpenScreen::key,
        transitionSpec = {
            if (isReduced) {
                ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = null)
            } else {
                ScreenChange.of(initialState, targetState).toTransform(distance)
            }
        },
        modifier = modifier.recordedIf(isRecordable),
    ) { shown ->
        val isOpen = shown == currentScreen
        val last = remember { Last(currentPage) }
        if (isOpen) last.page = currentPage
        // What is behind a page must not be visible through it. The player draws its own background.
        val background = if (shown.isPlayer) Color.Unspecified else MaterialTheme.colorScheme.background
        val recorded = Modifier.recordedIf(!isRecordable && shown.isRecordable)
        Box(recorded.fillMaxSize().background(background).then(if (isOpen) Modifier else Modifier.ignoresTouches())) {
            // An open screen never changes between the player and others.
            if (shown.isPlayer) {
                content(last.page, isOpen)
            } else {
                states.SaveableStateProvider(shown.key) { content(last.page, isOpen) }
            }
        }
    }
}

private class Last<T>(
    var page: T,
)

internal fun Modifier.ignoresTouches(): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

/** Open screens are where the user left them, like their scroll position, when going back. Closed ones forget it. */
@Composable
internal fun rememberScreenStates(openKeys: Set<String>): SaveableStateHolder {
    val states = rememberSaveableStateHolder()
    SideEffect {
        (states.keys - openKeys).forEach(states::removeState)
    }
    return states
}
