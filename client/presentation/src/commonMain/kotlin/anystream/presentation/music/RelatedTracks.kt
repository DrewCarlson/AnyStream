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
import anystream.client.api.MusicListensApiClient
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import kotlinx.coroutines.CancellationException

/** Music that fits to a track. */
sealed interface RelatedTracks {
    data object Loading : RelatedTracks

    data class Loaded(
        /** Without the track itself. */
        val tracks: List<MusicTrack>,
    ) : RelatedTracks

    data object Failed : RelatedTracks
}

/** Shown instead of the tracks, null when there are some. */
val RelatedTracks.message: String?
    get() = when (this) {
        RelatedTracks.Loading -> "Loading related music…"
        RelatedTracks.Failed -> "Couldn't load related music."
        is RelatedTracks.Loaded -> "No related music found.".takeIf { tracks.isEmpty() }
    }

@Composable
fun rememberRelatedTracks(
    listens: MusicListensApiClient,
    trackId: MetadataId,
): RelatedTracks =
    key(trackId) {
        val state by produceState<RelatedTracks>(RelatedTracks.Loading) {
            value = try {
                RelatedTracks.Loaded(
                    listens
                        .getMix(trackId)
                        .tracks
                        .filter { it.id != trackId }
                        .distinctBy { it.id },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                RelatedTracks.Failed
            }
        }
        state
    }
