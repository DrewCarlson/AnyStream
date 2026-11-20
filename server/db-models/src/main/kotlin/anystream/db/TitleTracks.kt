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
package anystream.db

import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.SubtitleTrack
import kotlinx.serialization.Serializable

/** What a user chose for a movie or show, the same tracks are looked for in its other files. */
@Serializable
data class TitleTracks(
    val audio: AudioTrack? = null,
    val subtitle: SubtitleTrack? = null,
    val hidesSubtitles: Boolean = false,
    /** Where an image [subtitle] was chosen, text is preferred for other files. */
    val imageSubtitleFile: MediaLinkId? = null,
)
