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
import anystream.models.VideoQuality
import anystream.models.api.DownloadConversion
import anystream.models.api.DownloadExtras
import anystream.models.api.DownloadInfo
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.NextDownloads
import anystream.models.findSimilarAudio
import anystream.models.findSimilarSubtitle
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant
import anystream.models.Episode as EpisodeModel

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

/** The title that was downloaded last is first, with all its episodes in their order. */
internal fun Collection<DownloadRecord>.inListOrder(): List<DownloadRecord> =
    groupBy { it.title.rootId }
        .values
        .sortedByDescending { records -> records.maxOf(DownloadRecord::createdAt) }
        .flatMap { records ->
            records.sortedWith(compareBy({ it.title.episode?.season }, { it.title.episode?.number }, DownloadRecord::createdAt))
        }

/** Null for titles that have no file of their own. */
fun MediaLookupResponse.toDownloadTitle(): DownloadTitle? =
    when (this) {
        is MovieResponse -> {
            DownloadTitle(movie.id, movie.title)
        }

        is EpisodeResponse -> {
            episode.toDownloadTitle(show.name, fileEpisodes)
        }

        else -> {
            null
        }
    }

internal fun NextDownloads.titleOf(file: NextDownloads.File) = file.episodes.first().toDownloadTitle(show.name, file.episodes)

private fun EpisodeModel.toDownloadTitle(
    showName: String,
    fileEpisodes: List<EpisodeModel>,
): DownloadTitle {
    val episodes = fileEpisodes.filter { it.seasonNumber == seasonNumber }.ifEmpty { listOf(this) }
    return DownloadTitle(
        mediaId = id,
        name = showName,
        episode = DownloadTitle.Episode(
            showId = showId,
            season = seasonNumber,
            number = episodes.first().number,
            last = episodes.last().number,
            name = episodes.joinToString(" / ") { it.name },
        ),
    )
}

/** A show whose next episodes are always on this device. */
@Serializable
data class KeptShow(
    val id: MetadataId,
    val name: String,
    /** How many files that weren't watched. */
    val count: Int,
    /** The user doesn't want these on the device. */
    val removed: Set<MediaLinkId> = emptySet(),
)

/** What a user chose for all downloads on this device. */
@Serializable
internal data class DownloadSettings(
    /** Null for the original. */
    val quality: VideoQuality? = null,
    val shows: List<KeptShow> = emptyList(),
)

/** What this version of the app stores, has to change when more is added. */
internal const val EXTRAS_VERSION = 1

/** What is on this device besides the file, as far as it isn't in [DownloadRecord.info]. */
@Serializable
data class StoredExtras(
    /** [EXTRAS_VERSION] once there is nothing left to load, 0 before. */
    val version: Int = 0,
    /** In bytes by name, in the folder of the download. */
    val files: Map<String, Long> = emptyMap(),
    /** In bytes by name, in a folder for all downloads of the user, as many have the same pictures. */
    val artwork: Map<String, Long> = emptyMap(),
    /** The files around an episode, also those of other seasons. They don't have to be on this device. */
    val previousEpisode: MediaLinkId? = null,
    val nextEpisode: MediaLinkId? = null,
    /** Where [files] are in the folder of the download, null for the folder itself. Two versions never use the same. */
    val directory: String? = null,
)

/** Describes a download, and is stored next to its files. */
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
    /** The most that the user wanted. */
    val quality: VideoQuality? = null,
    /** Of a file that the server converts and keeps for this download, see [DownloadInfo.conversion]. */
    val order: String? = null,
    /** The show that it was downloaded for, see [KeptShow]. Null when the user wanted this file. */
    val keptFor: MetadataId? = null,
    /** Null for videos. The file then belongs to every [AudioDownload] that has it. */
    val audio: AudioDownload.Kind? = null,
    val extras: StoredExtras = StoredExtras(),
    /** The complete file that this one replaces. It is kept and played until this one is complete. */
    val previous: DownloadRecord? = null,
) {
    /** The latest one is first. */
    internal val versions: List<DownloadRecord> get() = listOfNotNull(this, previous)

    /** @param revision the latest of the server, null when it isn't known. The player for audio only needs what is stored once. */
    internal fun hasExtras(revision: String?): Boolean =
        extras.version == EXTRAS_VERSION && (revision == null || audio != null || revision == info.extras)
}

/** @param latest of the same file. The tracks keep their order, their files are named after it. */
internal fun DownloadInfo.with(latest: DownloadExtras): DownloadInfo =
    copy(
        extras = latest.revision,
        source = source.copy(
            markers = latest.markers,
            subtitleTracks = source.subtitleTracks.withNew(latest.subtitleTracks),
            previewsUrl = latest.previewsUrl,
        ),
    )

/** Images are never added later. A converted file doesn't have them. */
internal fun List<SubtitleTrack>.withNew(latest: List<SubtitleTrack>): List<SubtitleTrack> =
    this + latest.filter { track -> !track.isImage && none { it.id == track.id } }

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
    val continues: Boolean get() = this is Waiting || this is Preparing || this == Running || this == Failed(Failed.Reason.OTHER)

    /** The server converts the file, or has others to convert before. */
    data class Preparing(
        val isRunning: Boolean,
    ) : DownloadStatus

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

            /** The server can't convert it, [DownloadConversion.problem] says why. */
            CONVERSION,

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

    /** Without the server, also while a newer version is still on its way. */
    val canPlay: Boolean get() = status == DownloadStatus.Complete || record.previous != null

    /** In bytes, with everything that belongs to it. */
    val size: Long get() = record.run { info.size + extras.files.values.sum() + extras.artwork.values.sum() }
}

/** The user can do something about it, [message] says what. */
class DownloadException(
    override val message: String,
    /** Whether other files would fail, too. */
    val stopsOthers: Boolean = false,
) : Exception(message)
