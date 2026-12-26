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
package anystream.service.stream.subtitle

import anystream.db.DownloadedSubtitleDao
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.SubtitleTrack
import anystream.models.api.DownloadedSubtitle
import anystream.models.api.OnlineSubtitle
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.writeBytes
import kotlin.time.Clock

private const val DOWNLOADED_PREFIX = "downloaded-"
private const val MAX_TITLE_LENGTH = 300

/** Keeps downloaded subtitles in the data folder, as the folders of the media can be read-only and belong to the user. */
@SingleIn(ServerScope::class)
@Inject
class SubtitleStore(
    private val dao: DownloadedSubtitleDao,
    @param:Named(DATA_PATH)
    private val dataPath: Path,
    private val extractor: SubtitleExtractor,
) {
    private val directory: Path get() = dataPath.resolve("downloaded-subtitles")

    /** Files are written before they are known, and must not be taken for forgotten ones. */
    private val lock = Mutex()

    /** Also those whose files are gone, so that they can be removed. */
    suspend fun find(mediaLinkId: MediaLinkId): List<DownloadedSubtitle> = dao.find(mediaLinkId)

    /** What players can choose, without subtitles whose files are gone. */
    suspend fun findTracks(mediaLinkId: MediaLinkId): Map<SubtitleTrack, Path> = findTracks(listOf(mediaLinkId))[mediaLinkId].orEmpty()

    suspend fun findTracks(mediaLinkIds: Collection<MediaLinkId>): Map<MediaLinkId, Map<SubtitleTrack, Path>> {
        val subtitles = dao.find(mediaLinkIds).ifEmpty { return emptyMap() }
        return withContext(IO) {
            subtitles.mapValues { (_, found) -> found.associate { it.toTrack() to it.file }.filterValues { it.exists() } }
        }
    }

    fun findFile(subtitle: DownloadedSubtitle): Path = subtitle.file

    /**
     * Store the [content] of [subtitle], or return what was stored for it before.
     *
     * @return null when the content is no subtitle.
     */
    suspend fun add(
        mediaLinkId: MediaLinkId,
        subtitle: OnlineSubtitle,
        content: ByteArray,
    ): DownloadedSubtitle? =
        lock.withLock {
            findStored(mediaLinkId, subtitle)?.let { return it }
            val downloaded = DownloadedSubtitle(
                id = ObjectId.next(),
                provider = subtitle.provider,
                fileId = subtitle.fileId,
                language = subtitle.language,
                title = subtitle.release
                    ?.trim()
                    ?.take(MAX_TITLE_LENGTH)
                    ?.ifEmpty { null },
                isForced = subtitle.isForced,
                isHearingImpaired = subtitle.isHearingImpaired,
                createdAt = Clock.System.now(),
            )
            var isStored = false
            try {
                withContext(IO) {
                    directory.createDirectories()
                    downloaded.file.writeBytes(content)
                }
                if (extractor.readExternal(downloaded.file, subtitle.language, frameRate = null).isEmpty()) return null
                // It is either known together with its file or not at all.
                withContext(NonCancellable) {
                    // From a backup that was restored without its files.
                    dao
                        .find(mediaLinkId)
                        .filter { it.provider == subtitle.provider && it.fileId == subtitle.fileId }
                        .forEach { dao.delete(mediaLinkId, it.id) }
                    dao.insert(mediaLinkId, downloaded)
                    isStored = true
                }
                downloaded
            } finally {
                if (!isStored) withContext(NonCancellable + IO) { runCatching { downloaded.file.deleteIfExists() } }
            }
        }

    /** What was downloaded before, null when its file is gone. */
    suspend fun findStored(
        mediaLinkId: MediaLinkId,
        subtitle: OnlineSubtitle,
    ): DownloadedSubtitle? {
        val stored = dao.find(mediaLinkId).filter { it.provider == subtitle.provider && it.fileId == subtitle.fileId }
        return withContext(IO) { stored.find { it.file.exists() } }
    }

    /** @return false when [mediaLinkId] has no such subtitle. */
    suspend fun delete(
        mediaLinkId: MediaLinkId,
        id: String,
    ): Boolean =
        lock.withLock {
            val subtitle = dao.find(mediaLinkId).find { it.id == id } ?: return false
            dao.delete(mediaLinkId, id).also { withContext(IO) { subtitle.file.deleteIfExists() } }
        }

    /** The database forgets subtitles with their video, but not their files. */
    suspend fun deleteForgotten() {
        lock.withLock {
            withContext(IO) {
                val files = if (directory.exists()) directory.listDirectoryEntries() else emptyList()
                if (files.isEmpty()) return@withContext
                val ids = dao.findAllIds()
                files.filter { it.nameWithoutExtension !in ids }.forEach { file ->
                    try {
                        file.deleteIfExists()
                    } catch (_: IOException) {
                        // Tried again the next time.
                    }
                }
            }
        }
    }

    private val DownloadedSubtitle.file: Path get() = directory.resolve("$id.srt")
}

fun DownloadedSubtitle.toTrack(): SubtitleTrack =
    SubtitleTrack(
        id = "$DOWNLOADED_PREFIX$id",
        codec = "subrip",
        language = language,
        title = title,
        isForced = isForced,
        isHearingImpaired = isHearingImpaired,
        isExternal = true,
    )
