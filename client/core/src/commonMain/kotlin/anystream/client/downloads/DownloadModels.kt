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
package anystream.client.downloads

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSource
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.api.DownloadInfo
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.findSimilarAudio
import anystream.models.findSimilarSubtitle
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

/** What the user sees of a movie or an episode while the server can't be asked. */
@Serializable
data class DownloadTitle(
    val mediaId: MetadataId,
    /** Of the movie or show. */
    val name: String,
    val episode: Episode? = null,
) {
    /** The show of an episode. Tracks are chosen for all of it. */
    internal val rootId: MetadataId get() = episode?.showId ?: mediaId

    /** @param last only for files with several episodes. */
    @Serializable
    data class Episode(
        val showId: MetadataId,
        val season: Int,
        val number: Int,
        val last: Int,
        val name: String,
    ) {
        val label: String get() = "S$season E$number${if (last == number) "" else "-$last"} · $name"
    }
}

/** Null for titles that have no file of their own. */
fun MediaLookupResponse.toDownloadTitle(): DownloadTitle? =
    when (this) {
        is MovieResponse -> {
            DownloadTitle(movie.id, movie.title)
        }

        is EpisodeResponse -> {
            val episodes = fileEpisodes.filter { it.seasonNumber == episode.seasonNumber }.ifEmpty { listOf(episode) }
            DownloadTitle(
                mediaId = episode.id,
                name = show.name,
                episode = DownloadTitle.Episode(
                    showId = show.id,
                    season = episode.seasonNumber,
                    number = episodes.first().number,
                    last = episodes.last().number,
                    name = episodes.joinToString(" / ") { it.name },
                ),
            )
        }

        else -> {
            null
        }
    }

/** Stored next to the files of a download. */
@Serializable
data class DownloadRecord(
    val mediaLinkId: MediaLinkId,
    val title: DownloadTitle,
    val info: DownloadInfo,
    val createdAt: Instant,
    /** What the user chose in the player. */
    val tracks: TrackChoice = TrackChoice(),
    /** The server doesn't know [tracks] yet. */
    val hasUnsentTracks: Boolean = false,
    /** The server has another file now. */
    val isOutdated: Boolean = false,
)

internal fun TrackChoice.with(newer: TrackChoice) = TrackChoice(newer.audioTrack ?: audioTrack, newer.subtitleTrack ?: subtitleTrack)

/** The tracks of [other] that are like the chosen ones of [source], null where it has none. */
internal fun TrackChoice.findSimilar(
    source: PlaybackSource,
    other: PlaybackSource,
): TrackChoice {
    val audio = source.audioTracks.find { it.index == audioTrack }
    val subtitle = source.subtitleTracks.find { it.id == subtitleTrack }
    val texts = other.subtitleTracks.filterNot(SubtitleTrack::isImage)
    return TrackChoice(
        audioTrack = audio?.let { findSimilarAudio(other.audioTracks, it) }?.index,
        subtitleTrack = subtitle?.let { findSimilarSubtitle(texts, it) }?.id
            ?: subtitleTrack.takeIf { it == TrackChoice.NO_SUBTITLES },
    )
}

/** A file on this device. Those of different users and versions are never the same. */
data class DownloadKey(
    val userId: UserId,
    val mediaLinkId: MediaLinkId,
    val version: String,
) {
    override fun toString(): String = "$userId/$mediaLinkId/$version"

    companion object {
        fun parse(value: String): DownloadKey? {
            val parts = value.split('/', limit = 3)
            return if (parts.size == 3) DownloadKey(UserId(parts[0]), MediaLinkId(parts[1]), parts[2]) else null
        }
    }
}

sealed interface DownloadStatus {
    /** Whether it will still receive the rest without the user. */
    val continues: Boolean get() = this is Waiting || this == Running || this == Failed(Failed.Reason.OTHER)

    /** It continues on its own. */
    data class Waiting(
        val reason: Reason,
    ) : DownloadStatus {
        enum class Reason { QUEUE, NETWORK, WIFI, SPACE }
    }

    data object Running : DownloadStatus

    data object Complete : DownloadStatus

    data class Failed(
        val reason: Reason,
    ) : DownloadStatus {
        enum class Reason {
            /** The server has another file now. */
            REPLACED,

            /** The server doesn't have it, or the user may not see it. */
            MISSING,

            SPACE,

            /** Something else, trying it again can help. */
            OTHER,
        }
    }
}

data class DownloadItem(
    val record: DownloadRecord,
    val status: DownloadStatus,
    /** Of 0 to 1. */
    val progress: Float,
    /** Where it continues, null when it wasn't started or was watched to the end. */
    val position: Duration?,
) {
    val mediaLinkId: MediaLinkId get() = record.mediaLinkId
}

/** The user can do something about it, [message] says what. */
class DownloadException(
    override val message: String,
) : Exception(message)
