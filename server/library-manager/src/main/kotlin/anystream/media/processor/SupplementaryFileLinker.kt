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
package anystream.media.processor

import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.filename
import java.nio.file.Path

/**
 * Associates SUBTITLE / IMAGE files with the metadata of the video they belong
 * to in the same directory.
 *
 * A file belongs to the video with the longest stem that its own stem starts
 * with. Allowed trailing forms (case-insensitive):
 *   Subtitles: `.{ext}`, `.{lang}.{ext}`, `.{lang}.{forced|sdh|cc|hi}.{ext}`
 *     where ext ∈ {srt, vtt, ass, ssa, sub}
 *   Images:    `-poster.{ext}`, `-fanart.{ext}`, `-thumb.{ext}`,
 *              `.poster.{ext}`, `.fanart.{ext}`, `.thumb.{ext}`
 *
 * Otherwise a file naming a TV episode (e.g. `Show.S01E01.en.srt` next to
 * `Show.S01E01.1080p.mkv`) belongs to the video of that episode.
 *
 * Any other name (e.g. `English.srt`) is only linked when every video in the
 * directory has the same metadata, which includes directories with one video.
 */
object SupplementaryFileLinker {
    private val subtitleExt = setOf("srt", "vtt", "ass", "ssa", "sub")
    private val imageMarkers = setOf("poster", "fanart", "thumb", "backdrop", "banner")
    private val subtitleQualifiers = setOf("forced", "sdh", "cc", "hi", "default")
    private val tvParser = TvFileNameParser()

    /**
     * Link the supplementary files in [directoryId] to their videos, replacing
     * or clearing wrong links and leaving correct ones untouched.
     */
    suspend fun linkDirectory(
        mediaLinkDao: MediaLinkDao,
        directoryId: DirectoryId,
    ) {
        val (videos, others) = mediaLinkDao
            .findByDirectoryId(directoryId)
            .partition { it.descriptor.isMediaFileLink() }
        if (videos.isEmpty()) return
        val anyMatched = videos.any { it.metadataId != null }

        others.forEach { file ->
            val video = findVideo(file, videos)
            val metadataId = video?.metadataId
            val rootMetadataId = video?.rootMetadataId ?: metadataId
            if (file.metadataId != metadataId || file.rootMetadataId != rootMetadataId) {
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(file.id, metadataId, rootMetadataId))
            }
            // Files without a video are READY too, otherwise they are reported as unmatched media.
            if (anyMatched && file.lifecycleState != LifecycleState.READY.name) {
                mediaLinkDao.setLifecycleState(file.id, LifecycleState.READY)
            }
        }
    }

    /** Visible for testing. */
    internal fun findVideo(
        file: MediaLink,
        videos: List<MediaLink>,
    ): MediaLink? {
        val named = videos
            .filter { video ->
                stemOf(video.filename)?.let { isSupplementaryName(it, file.filename, file.descriptor) } == true
            }.maxWithOrNull(compareBy({ it.filename.substringBeforeLast('.').length }, { it.metadataId != null }))
        if (named != null) return named

        val episode = episodeOf(file)
        val candidates = if (episode == null) {
            videos
        } else {
            // Never fall back to a video of another episode, e.g. for a subtitle left behind by a deleted one.
            videos.filter { episodeOf(it)?.isSameAs(episode) == true }.ifEmpty {
                videos.takeIf { all -> all.all { episodeOf(it) == null } }.orEmpty()
            }
        }
        return candidates.firstOrNull()?.takeIf { first -> candidates.all { it.metadataId == first.metadataId } }
    }

    private fun episodeOf(link: MediaLink): ParsedFileNameResult.Tv.EpisodeFile? {
        if (link.mediaKind != MediaKind.TV) return null
        return tvParser.parseFileName(Path.of(link.filename)) as? ParsedFileNameResult.Tv.EpisodeFile
    }

    /** Names like `Show - 01 - Title` have no season number, which matches any season. */
    private fun ParsedFileNameResult.Tv.EpisodeFile.isSameAs(other: ParsedFileNameResult.Tv.EpisodeFile): Boolean =
        episodeNumber == other.episodeNumber &&
            (seasonNumber == null || other.seasonNumber == null || seasonNumber == other.seasonNumber)

    /** Visible for testing. */
    internal fun isSupplementaryName(
        videoStem: String,
        siblingFilename: String,
        descriptor: Descriptor,
    ): Boolean {
        val siblingStem = stemOf(siblingFilename) ?: return false
        val ext = siblingFilename.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return false

        return when (descriptor) {
            Descriptor.SUBTITLE -> matchesSubtitle(videoStem, siblingStem, ext)
            Descriptor.IMAGE -> matchesImage(videoStem, siblingStem, ext)
            else -> false
        }
    }

    private fun matchesSubtitle(
        videoStem: String,
        siblingStem: String,
        ext: String,
    ): Boolean {
        if (ext !in subtitleExt) return false
        // Exact stem match: `movie.srt` ↔ `movie.mkv`
        if (siblingStem.equals(videoStem, ignoreCase = true)) return true
        if (!siblingStem.regionMatches(0, videoStem, 0, videoStem.length, ignoreCase = true)) {
            return false
        }
        val tail = siblingStem.substring(videoStem.length)
        if (!tail.startsWith('.')) return false
        // tail looks like `.eng`, `.eng.forced`, `.fr.sdh`, etc.
        val parts = tail.removePrefix(".").split('.')
        return when (parts.size) {
            // `.lang`
            1 -> parts[0].isNotEmpty()

            // `.lang.qualifier`
            2 -> parts[1].lowercase() in subtitleQualifiers

            else -> false
        }
    }

    private fun matchesImage(
        videoStem: String,
        siblingStem: String,
        ext: String,
    ): Boolean {
        // `movie-poster.jpg` / `movie.poster.jpg`
        if (!siblingStem.regionMatches(0, videoStem, 0, videoStem.length, ignoreCase = true)) {
            return false
        }
        val tail = siblingStem.substring(videoStem.length)
        if (tail.isEmpty()) return false
        val marker = when {
            tail.startsWith('-') -> tail.removePrefix("-")
            tail.startsWith('.') -> tail.removePrefix(".")
            else -> return false
        }.lowercase()
        // `.eng` or `-eng` shouldn't qualify as an image marker; restrict to the known set.
        return marker in imageMarkers && ext.isNotEmpty()
    }

    private fun stemOf(filename: String): String? {
        val dot = filename.lastIndexOf('.')
        if (dot <= 0) return null
        return filename.substring(0, dot)
    }
}
