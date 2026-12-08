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
import anystream.client.api.MusicApiClient
import anystream.models.Lyrics
import anystream.models.MediaLinkId
import kotlinx.coroutines.CancellationException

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
        LyricsState.Loading -> "Loading the lyrics…"
        LyricsState.Failed -> "The lyrics couldn't be loaded."
        is LyricsState.Loaded -> "This track has no lyrics.".takeIf { lyrics.lines.isEmpty() }
    }

@Composable
fun rememberLyrics(
    music: MusicApiClient,
    mediaLinkId: MediaLinkId,
): LyricsState =
    key(mediaLinkId) {
        val state by produceState<LyricsState>(LyricsState.Loading) {
            value = try {
                LyricsState.Loaded(music.getLyrics(mediaLinkId))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                LyricsState.Failed
            }
        }
        state
    }
