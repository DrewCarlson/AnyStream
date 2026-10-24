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
package anystream.components.media

import anystream.models.*
import anystream.models.api.*
import kotlin.time.Duration

internal class MediaDetails(
    val response: MediaLookupResponse,
) {
    val item = when (response) {
        is MovieResponse -> response.toMediaItem()
        is TvShowResponse -> response.toMediaItem()
        is SeasonResponse -> response.toMediaItem()
        is EpisodeResponse -> response.toMediaItem()
    }
    val title = if (response is EpisodeResponse) response.episode.name else item.contentTitle
    val rootId = item.rootMetadataId ?: item.mediaId
    val posterId = if (response is EpisodeResponse) response.show.id else item.mediaId
    val label = when (response) {
        is MovieResponse -> "Movie"
        is TvShowResponse -> "Series"
        is SeasonResponse -> "Season"
        is EpisodeResponse -> "Episode"
    }
    val tagline = when (response) {
        is MovieResponse -> response.movie.tagline
        is TvShowResponse -> response.tvShow.tagline
        else -> null
    }?.takeIf(String::isNotBlank)
    val playable = response.mediaLinks.firstOrNull { it.id == item.playbackState?.mediaLinkId && it.canPlay() }
        ?: response.mediaLinks.firstOrNull { it.canPlay() }
    val runtime = item.runtime?.takeIf { it > Duration.ZERO }
        ?: response.streamEncodings[playable?.id]?.firstOrNull { it.type == StreamEncodingType.VIDEO }?.duration
    val rating = item.contentRating ?: (response as? EpisodeResponse)?.show?.contentRating
    val subtitle = when (response) {
        is EpisodeResponse -> "Season ${response.episode.seasonNumber} · Episode ${response.episode.number}"
        is SeasonResponse -> response.season.name
        else -> null
    }
    val facts = listOfNotNull(
        item.releaseYear,
        when (response) {
            is TvShowResponse -> "${response.seasons.size} seasons"
            is SeasonResponse -> "${response.episodes.size} episodes"
            else -> runtime?.asFriendlyString()?.takeIf(String::isNotBlank)
        },
        item.genres.joinToString(" · ") { it.name }.takeIf(String::isNotBlank),
    )
}

internal fun MediaLink.canPlay() = descriptor.isMediaFileLink() && (lifecycleState == null || lifecycleState == "READY")

internal fun List<StreamEncoding>.video() =
    firstOrNull { it.type == StreamEncodingType.VIDEO && it.default }
        ?: firstOrNull { it.type == StreamEncodingType.VIDEO }

internal fun StreamEncoding.quality(): String? {
    val height = height ?: return null
    val resolution = when {
        height >= 2160 -> "4K"
        height >= 1080 -> "1080p"
        height >= 720 -> "720p"
        else -> "${height}p"
    }
    return resolution + if (colorTransfer in setOf("smpte2084", "arib-std-b67")) " HDR" else ""
}

internal fun Long.fileSize(): String =
    when {
        this >= 1_000_000_000 -> "${(this / 100_000_000.0).toInt() / 10.0} GB"
        this >= 1_000_000 -> "${(this / 100_000.0).toInt() / 10.0} MB"
        this >= 1_000 -> "${this / 1_000} KB"
        else -> "$this B"
    }
