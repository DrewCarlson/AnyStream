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

import anystream.client.downloads.AudioDownload.Key
import anystream.client.downloads.AudioDownload.Kind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.models.api.PlaybackProgress
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

/** Like on the server, less than this is left of a finished book. */
private val MAX_REMAINING = 1.minutes
private const val MAX_REMAINING_SHARE = 0.05

/** An album, a playlist or an audiobook on this device. Its files are downloads of their own, which several can share. */
@Serializable
data class AudioDownload(
    val key: Key,
    val name: String,
    /** Who made it. */
    val artist: String? = null,
    val coverId: MetadataId? = null,
    val tracks: List<MusicTrack> = emptyList(),
    /** Null for music. */
    val book: AudiobookResponse? = null,
) {
    @Serializable
    data class Key(
        val kind: Kind,
        /** Of the title or playlist. */
        val id: String,
    )

    @Serializable
    enum class Kind { ALBUM, PLAYLIST, AUDIOBOOK }

    val mediaLinkIds: List<MediaLinkId>
        get() = (book?.parts?.map { it.mediaLinkId } ?: tracks.map { it.mediaLinkId }).distinct()

    internal fun titleOf(mediaLinkId: MediaLinkId): DownloadTitle =
        book?.run { DownloadTitle(book.id, book.title) }
            ?: tracks.first { it.mediaLinkId == mediaLinkId }.run { DownloadTitle(id, title) }

    internal fun coversOf(mediaLinkId: MediaLinkId): Set<MetadataId> =
        if (mediaLinkId !in mediaLinkIds) emptySet() else setOfNotNull(coverId, tracks.find { it.mediaLinkId == mediaLinkId }?.coverId)

    internal fun withProgress(progress: AudiobookProgress?) = copy(book = book?.run { copy(book = book.copy(progress = progress)) })

    /** Null when nothing is left. A book can't be played without one of its files. */
    internal fun without(mediaLinkId: MediaLinkId): AudioDownload? {
        if (mediaLinkId !in mediaLinkIds) return this
        if (book != null) return null
        return copy(tracks = tracks.filterNot { it.mediaLinkId == mediaLinkId }).takeIf { it.tracks.isNotEmpty() }
    }

    /**
     * What the server has now, with those that are only [missing] there for the moment.
     *
     * @param missing files that aren't in [fresh].
     */
    internal fun updatedBy(
        fresh: AudioDownload,
        missing: Set<MediaLinkId>,
    ): AudioDownload =
        when {
            missing.isEmpty() -> fresh.withProgress(null)

            // The positions in it would be others.
            book != null -> this

            else -> fresh.copy(tracks = fresh.tracks + tracks.filter { it.mediaLinkId in missing })
        }
}

data class AudioDownloadItem(
    /** A book has the position of the user. */
    val download: AudioDownload,
    val status: DownloadStatus,
    /** Of 0 to 1. */
    val progress: Float,
    /** Those that the device knows more about, in no order. */
    val files: List<DownloadItem>,
) {
    val key: Key get() = download.key

    /** In bytes. Tracks can have the same cover. */
    val size: Long
        get() {
            val covers = files.flatMap { it.record.extras.artwork.entries }.associate { it.toPair() }
            return files.sumOf { it.record.run { info.size + extras.files.values.sum() } } + covers.values.sum()
        }

    val fileCount: Int get() = download.mediaLinkIds.size
    val completeCount: Int get() = files.count { it.status == DownloadStatus.Complete }
    val isOutdated: Boolean get() = files.any { it.record.isOutdated }

    /** What can be played without the server. */
    val playableTracks: List<MusicTrack>
        get() {
            val complete = files.filter { it.status == DownloadStatus.Complete }.map { it.mediaLinkId }.toSet()
            return download.tracks.filter { it.mediaLinkId in complete }
        }
}

fun MusicAlbumResponse.toAudioDownload() = AudioDownload(Key(Kind.ALBUM, album.id.value), album.title, album.artist, album.coverId, tracks)

fun MusicPlaylistResponse.toAudioDownload() =
    AudioDownload(
        key = Key(Kind.PLAYLIST, playlist.id.value),
        name = playlist.name,
        coverId = tracks.firstNotNullOfOrNull { it.coverId },
        tracks = tracks,
    )

fun AudiobookResponse.toAudioDownload() =
    AudioDownload(Key(Kind.AUDIOBOOK, book.id.value), book.title, book.authors.joinToString().ifEmpty { null }, book.coverId, book = this)

/** @param isStarting whether the server is still asked about files that aren't in [items]. */
internal fun AudioDownload.toItem(
    items: List<DownloadItem>,
    isStarting: Boolean,
): AudioDownloadItem {
    val ids = mediaLinkIds.toSet()
    val files = items.filter { it.mediaLinkId in ids }
    val statuses = files.map(DownloadItem::status)
    val status = when {
        statuses.count { it == DownloadStatus.Complete } == ids.size -> DownloadStatus.Complete

        else -> statuses.find { it == DownloadStatus.Running }
            ?: statuses.find { it is DownloadStatus.Waiting || it is DownloadStatus.Preparing }
            ?: DownloadStatus.Waiting(DownloadStatus.Waiting.Reason.QUEUE).takeIf { isStarting }
            ?: statuses.find { it is DownloadStatus.Failed }
            ?: DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER)
    }
    val progress = files.sumOf { if (it.status == DownloadStatus.Complete) 1.0 else it.progress.toDouble() } / ids.size.coerceAtLeast(1)
    return AudioDownloadItem(this, status, progress.toFloat(), files)
}

/** Where the user is in the book after [played], null when it has no such file. */
internal fun AudiobookResponse.progressAfter(played: PlaybackProgress): AudiobookProgress? {
    val part = parts.find { it.mediaLinkId == played.mediaLinkId } ?: return null
    val end = parts.last().run { start + duration }
    val position = part.start + played.position.coerceIn(ZERO, part.duration)
    val isFinished = end.isPositive() && end - position <= minOf(MAX_REMAINING, end * MAX_REMAINING_SHARE)
    return AudiobookProgress(position, played.updatedAt, isFinished)
}

/** The position in the [books] that have the file. */
internal fun OfflineProgress.withBooks(
    books: List<AudioDownload>,
    played: PlaybackProgress,
): OfflineProgress {
    val changed = books.mapNotNull { it.book }.mapNotNull { content ->
        val progress = content.progressAfter(played) ?: return@mapNotNull null
        val files = content.parts.map { it.mediaLinkId }
        // The player of the previous file can be closed after the next one has started.
        val isLate = entries.any { it.progress.mediaLinkId in files && it.progress.updatedAt > played.updatedAt }
        if (isLate) null else content.book.id to progress
    }
    return copy(books = this.books + changed)
}

internal fun OfflineProgress.withBook(
    bookId: MetadataId,
    progress: AudiobookProgress?,
) = copy(books = if (progress == null) books - bookId else books + (bookId to progress))
