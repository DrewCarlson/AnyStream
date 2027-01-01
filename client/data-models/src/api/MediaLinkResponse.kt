/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.models.api

import anystream.models.BonusFile
import anystream.models.MediaItem
import anystream.models.MediaLink
import anystream.models.toMediaItem
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Poko
@Serializable
class MediaLinkResponse(
    val mediaLink: MediaLink,
    val metadata: MediaLookupResponse?,
    /** For a bonus file, then [metadata] is the movie or show it belongs to. */
    val bonusFile: BonusFile? = null,
)

/** Where a browser can download a file with a plain link, for a day. */
@Poko
@Serializable
class FileDownloadResponse(
    val path: String,
)

/** What a player calls the file, null when it isn't known. */
fun MediaLinkResponse.toPlayedItem(): MediaItem? {
    val item = when (metadata) {
        is MovieResponse -> metadata.toMediaItem()
        is EpisodeResponse -> metadata.toMediaItem(concise = true)
        is TvShowResponse -> metadata.toMediaItem()
        else -> null
    }
    if (item == null || bonusFile == null) return item
    return MediaItem(
        mediaId = item.mediaId,
        contentTitle = item.contentTitle,
        subtitle1 = bonusFile.title,
        overview = "",
        releaseDate = null,
        mediaLinks = emptyList(),
        mediaType = item.mediaType,
    )
}
