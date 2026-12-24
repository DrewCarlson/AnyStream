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
package anystream.ui.video

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.api.CinemaVideo
import anystream.ui.theme.Space
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * Plays what comes before a movie with the same player, so that the movie also follows in the background.
 *
 * @param findVideos to play before a file, null when everything starts at once.
 */
@Stable
internal class CinemaIntro(
    private val scope: CoroutineScope,
    private val playerHandle: PlayerHandle,
    private val findVideos: (suspend (MediaLinkId) -> List<CinemaVideo>)?,
) {
    private var videos by mutableStateOf(emptyList<CinemaVideo>())
    private var movieId: MediaLinkId? = null
    private var job: Job? = null

    /** Null while the movie itself is playing. */
    val current: CinemaVideo? get() = videos.firstOrNull()
    val hasMore: Boolean get() = videos.size > 1

    init {
        combine(playerHandle.stateFlow, playerHandle.mediaLinkIdFlow) { _, _ -> }
            .onEach { if (isOver()) skip() }
            .launchIn(scope)
    }

    /** What can't be played is left out. */
    private fun isOver(): Boolean {
        val state = playerHandle.stateFlow.value
        return (state == PlayerHandle.State.ENDED || state == PlayerHandle.State.ERROR) &&
            current != null &&
            playerHandle.mediaLinkIdFlow.value == current?.mediaLinkId
    }

    /** @param startAt of a movie that continues without anything before it. */
    fun start(
        mediaLinkId: MediaLinkId,
        startAt: Duration? = null,
    ) {
        job?.cancel()
        movieId = mediaLinkId
        videos = emptyList()
        if (findVideos == null || startAt != null) return playerHandle.loadMediaLink(mediaLinkId, startAt)
        job = scope.launch { play(findVideos(mediaLinkId)) }
    }

    fun skip() {
        if (current != null) play(videos.drop(1))
    }

    fun skipAll() {
        if (current != null) play(emptyList())
    }

    private fun play(videos: List<CinemaVideo>) {
        this.videos = videos
        (current?.mediaLinkId ?: movieId)?.let { playerHandle.loadMediaLink(it) }
    }
}

/** @param takesFocus for a remote control, unless the user is somewhere in the controls. */
@Composable
internal fun CinemaSkipButtons(
    intro: CinemaIntro,
    isTelevision: Boolean,
    takesFocus: Boolean,
    focus: PlayerFocusState,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    Row(
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        modifier = modifier.playerPadding(WindowInsetsSides.Horizontal, isTelevision).padding(horizontal = 16.dp),
    ) {
        SkipButton("Skip", intro::skip, focus, Modifier.focusRequester(focusRequester))
        if (intro.hasMore) SkipButton("Skip all", intro::skipAll, focus)
    }
    if (takesFocus) LaunchedEffect(Unit) { focusRequester.requestFocus() }
}

@Composable
private fun SkipButton(
    label: String,
    onClick: () -> Unit,
    focus: PlayerFocusState,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
        modifier = modifier
            .onFocusChanged { focus.onPartFocusChanged(PlayerFocus.SKIP_BUTTON, it.hasFocus) }
            .focusBorder(ButtonDefaults.shape),
    ) { Text(label) }
}
