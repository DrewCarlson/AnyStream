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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import anystream.client.api.MusicApiClient
import anystream.models.Lyrics
import anystream.models.MediaLinkId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.time.Duration

/** What is shown while nothing is sung. */
const val INSTRUMENTAL_LINE = "♪"

sealed interface LyricsState {
    data object Loading : LyricsState

    /** Without any line when the track has none. */
    data class Loaded(
        val lyrics: Lyrics,
    ) : LyricsState

    data object Failed : LyricsState
}

val LyricsState.message: String?
    get() = when (this) {
        LyricsState.Loading -> "Loading lyrics…"
        LyricsState.Failed -> "Couldn't load the lyrics."
        is LyricsState.Loaded -> "This track has no lyrics.".takeIf { lyrics.lines.isEmpty() }
    }

/** @param findStored those on this device, null when there are none. */
suspend fun loadLyrics(
    music: MusicApiClient,
    mediaLinkId: MediaLinkId,
    findStored: suspend (MediaLinkId) -> Lyrics?,
): LyricsState {
    val stored = findStored(mediaLinkId)
    return try {
        // They can have been added later.
        LyricsState.Loaded(stored?.takeIf { it.lines.isNotEmpty() } ?: music.getLyrics(mediaLinkId))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        stored?.let(LyricsState::Loaded) ?: LyricsState.Failed
    }
}

/** @param findStored see [loadLyrics]. */
@Composable
fun rememberLyrics(
    music: MusicApiClient,
    mediaLinkId: MediaLinkId,
    findStored: suspend (MediaLinkId) -> Lyrics?,
): LyricsState {
    val currentFindStored by rememberUpdatedState(findStored)
    return key(mediaLinkId) {
        val state by produceState<LyricsState>(LyricsState.Loading) {
            value = loadLyrics(music, mediaLinkId, currentFindStored)
        }
        state
    }
}

/**
 * Follow the playback clock only while timed lyrics are on screen. Wake near the
 * next timestamp and recheck the clock so a stall never advances the words.
 * Observable position changes also wake us on seeks, including while paused.
 */
@Composable
fun rememberLyricsLine(
    lyrics: Lyrics,
    playing: Boolean,
    position: () -> Duration,
): Int? {
    if (!lyrics.isSynchronized) return null
    val clock by rememberUpdatedState(position)
    return key(lyrics) {
        val initial = remember { lyrics.findLine(clock()) }
        val line by produceState(initial, playing) {
            snapshotFlow { clock() }.collectLatest { reported ->
                var now = reported
                while (true) {
                    val index = lyrics.findLine(now)
                    value = index
                    if (!playing) break
                    val next = lyrics.lines.getOrNull((index ?: -1) + 1)?.start
                    val wait = next?.minus(now)?.inWholeMilliseconds ?: 250L
                    delay(wait.coerceIn(16L, 250L))
                    now = clock()
                }
            }
        }
        line
    }
}
