/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.api.ThemeMusic
import anystream.components.media.MediaDetails
import anystream.models.MetadataId
import anystream.music.LocalMusicPlayer
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.MediaScreenModel
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import org.w3c.dom.Audio
import org.w3c.dom.events.Event
import org.w3c.dom.url.URL
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

private const val VOLUME = 0.25

/** Nothing is loaded for pages that the user only passes. */
private val START_DELAY = 1.seconds

/** Quietly plays the music of the movie or show whose page is open, until something else is played or the tab is hidden. */
@Composable
internal fun ThemeMusicEffect(screen: ScreenModel) {
    val client = LocalAnyStreamClient.current
    val playingId by playerMediaLinkId.collectAsState()
    // It can also be paused.
    val hasMusic = LocalMusicPlayer.current.run { queue != null && !isRestored }
    var lastTitleId by remember { mutableStateOf<MetadataId?>(null) }
    val titleId = when (screen) {
        is MediaScreenModel.Loaded -> remember(screen.response) { MediaDetails(screen.response).rootId }
        is MediaScreenModel.Loading -> lastTitleId
        else -> null
    }
    SideEffect { lastTitleId = titleId }
    if (titleId == null || playingId != null || hasMusic || !client.playbackPreferences.playsThemeMusic || isDataSaved()) return
    LaunchedEffect(client, titleId) {
        delay(START_DELAY)
        val music = client.themes.getTheme(titleId) ?: return@LaunchedEffect
        try {
            if (document.asDynamic().hidden != true) music.play()
        } catch (_: Throwable) {
            // Browsers refuse sound until the user has clicked something, and don't play every format.
            currentCoroutineContext().ensureActive()
        }
    }
}

/** Unknown in some browsers. */
private fun isDataSaved(): Boolean =
    window.navigator
        .asDynamic()
        .connection
        ?.saveData == true

private suspend fun ThemeMusic.play() {
    val url = URL.createObjectURL(Blob(arrayOf(data), BlobPropertyBag(type = contentType.orEmpty())))
    val audio = Audio(url)
    var onEnd: (Event) -> Unit = {}
    try {
        audio.volume = VOLUME
        audio.play().await()
        suspendCancellableCoroutine<Unit> { continuation ->
            onEnd = { if (continuation.isActive) continuation.resume(Unit) }
            audio.addEventListener("ended", onEnd)
            audio.addEventListener("error", onEnd)
            document.addEventListener("visibilitychange", onEnd)
        }
    } finally {
        document.removeEventListener("visibilitychange", onEnd)
        audio.pause()
        URL.revokeObjectURL(url)
    }
}
