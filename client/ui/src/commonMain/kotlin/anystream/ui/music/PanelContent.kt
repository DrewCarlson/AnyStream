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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.music.LyricsState
import anystream.presentation.music.RelatedTracks

/** What the tabs have loaded for a track. It's kept while the player is closed. */
@Stable
internal class PanelContent {
    var lyrics by mutableStateOf<LyricsState>(LyricsState.Loading)
        private set
    private var lyricsOf: MediaLinkId? = null

    var related by mutableStateOf<RelatedTracks>(RelatedTracks.Loading)
        private set

    /** The track that [related] belongs to. */
    var relatedOf by mutableStateOf<MetadataId?>(null)
        private set

    suspend fun updateLyrics(
        mediaLinkId: MediaLinkId,
        load: suspend (MediaLinkId) -> LyricsState,
    ) {
        val known = (lyrics as? LyricsState.Loaded)?.takeIf { lyricsOf == mediaLinkId }
        // They can be added later.
        if (known?.lyrics?.lines?.isNotEmpty() == true) return
        if (known == null) lyrics = LyricsState.Loading
        lyricsOf = mediaLinkId
        lyrics = load(mediaLinkId)
    }

    /** The music for the last track stays until there is other music. */
    suspend fun updateRelated(
        trackId: MetadataId,
        load: suspend (MetadataId) -> RelatedTracks,
    ) {
        if (related is RelatedTracks.Loaded && relatedOf == trackId) return
        if (related is RelatedTracks.Failed) related = RelatedTracks.Loading
        val loaded = load(trackId)
        relatedOf = trackId
        related = loaded
    }
}
