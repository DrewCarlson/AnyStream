/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import anystream.client.SkipMode
import anystream.models.MediaLinkId
import anystream.presentation.player.PlayNext
import anystream.presentation.player.UpNextOffer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val next = PlayNext(MediaLinkId("next"), "S1 E2 · The Second One")

/** Scenes must be used by one thread at a time. */
private val dispatcher = Dispatchers.Default.limitedParallelism(1)

/** Counts how often the next episode was started. */
private class Prompt(
    position: Duration = 40.minutes,
    state: PlayerHandle.State = PlayerHandle.State.ENDED,
    playWhenReady: Boolean = true,
    lifecycleState: Lifecycle.State = Lifecycle.State.RESUMED,
    isBlocked: Boolean = false,
    isInPictureInPicture: Boolean = false,
    mediaLinkId: MediaLinkId = PLAYED_LINK,
    startsNext: Boolean = true,
    isAsking: Boolean = false,
) {
    var starts = 0
    private val nextOffer = UpNextOffer().apply { if (isAsking) ask() }
    private val playerHandle = StubPlayerHandle(position).apply {
        stateFlow.value = state
        playWhenReadyFlow.value = playWhenReady
    }
    private val lifecycleOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = lifecycleState }
    }
    val scene = ImageComposeScene(width = 360, height = 640, coroutineContext = dispatcher) {
        CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
            Box(Modifier.fillMaxSize()) {
                PlayerPrompt(
                    playerHandle = playerHandle,
                    mediaLinkId = mediaLinkId,
                    next = next,
                    nextOffer = nextOffer,
                    isUpNextShown = false,
                    startsNext = startsNext,
                    isBlocked = isBlocked,
                    isInPictureInPicture = isInPictureInPicture,
                    areControlsVisible = true,
                    controlsHeight = 100.dp,
                    isTelevision = false,
                    usesKeys = false,
                    skipMode = SkipMode.BUTTON,
                    focus = PlayerFocusState(),
                    state = PromptState(),
                    onSkip = { position, _ -> playerHandle.seekByUser(position) },
                    onStartNext = { starts += 1 },
                    onPlayNext = {},
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
        }
    }
}

class PlayerPromptTest :
    FunSpec({
        test("the next episode only starts by itself when someone watched the end") {
            withContext(dispatcher) {
                val watched = Prompt()
                val inSmallWindow = Prompt(lifecycleState = Lifecycle.State.STARTED, isInPictureInPicture = true)
                val others = listOf(
                    Prompt(position = 39.minutes + 45.seconds, state = PlayerHandle.State.READY),
                    Prompt(playWhenReady = false),
                    Prompt(lifecycleState = Lifecycle.State.CREATED),
                    Prompt(isBlocked = true),
                    // The sleep timer is about to pause.
                    Prompt(startsNext = false),
                    Prompt(isAsking = true),
                    // It still reports the end of the previous episode.
                    Prompt(mediaLinkId = MediaLinkId("3")),
                )
                val all = others + watched + inSmallWindow
                val start = TimeSource.Monotonic.markNow()

                suspend fun renderUntil(time: Duration) {
                    while (start.elapsedNow() < time) {
                        all.forEach { it.scene.render(start.elapsedNow().inWholeNanoseconds).close() }
                        delay(50.milliseconds)
                    }
                }
                try {
                    renderUntil(8.seconds)
                    watched.starts shouldBe 0
                    renderUntil(13.seconds)
                    watched.starts shouldBe 1
                    inSmallWindow.starts shouldBe 1
                    others.map { it.starts } shouldBe List(others.size) { 0 }
                } finally {
                    all.forEach { it.scene.close() }
                }
            }
        }
    })
