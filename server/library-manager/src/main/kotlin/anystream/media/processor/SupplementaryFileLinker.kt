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
import anystream.models.Descriptor
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.filename

/**
 * Associates sibling SUBTITLE / IMAGE files in the same directory with the
 * matched [video]'s metadata.
 *
 * A subtitle/image is "supplementary" to a video when it lives in the same
 * `directory_id` and its filename stem starts with the video's stem. Allowed
 * trailing forms (case-insensitive):
 *   Subtitles: `.{ext}`, `.{lang}.{ext}`, `.{lang}.{forced|sdh|cc}.{ext}`
 *     where ext ∈ {srt, vtt, ass, ssa, sub}
 *   Images:    `-poster.{ext}`, `-fanart.{ext}`, `-thumb.{ext}`,
 *              `.poster.{ext}`, `.fanart.{ext}`, `.thumb.{ext}`
 *
 * Anything else (e.g. `other-movie.srt` next to `movie.mkv`) is left alone.
 */
object SupplementaryFileLinker {
    private val subtitleExt = setOf("srt", "vtt", "ass", "ssa", "sub")
    private val imageMarkers = setOf("poster", "fanart", "thumb", "backdrop", "banner")
    private val subtitleQualifiers = setOf("forced", "sdh", "cc", "default")

    /**
     * Given a [video] media link and its [siblings] in the same directory,
     * return the supplementary subset that should inherit `metadataId`.
     */
    fun selectSupplementaryFiles(
        video: MediaLink,
        siblings: List<MediaLink>,
    ): List<MediaLink> {
        val videoStem = stemOf(video.filename) ?: return emptyList()
        return siblings.filter { sibling ->
            sibling.id != video.id &&
                sibling.directoryId == video.directoryId &&
                (sibling.descriptor == Descriptor.SUBTITLE || sibling.descriptor == Descriptor.IMAGE) &&
                isSupplementaryName(videoStem, sibling.filename, sibling.descriptor)
        }
    }

    /**
     * Sweep siblings of [video] in the same directory and persist
     * `metadata_id` / `root_metadata_id` for the matching supplementary files.
     * No-op when [metadataId] is null. Returns the number of links updated.
     */
    suspend fun linkSiblings(
        mediaLinkDao: MediaLinkDao,
        video: MediaLink,
        metadataId: MetadataId?,
        rootMetadataId: MetadataId?,
    ): Int {
        if (metadataId == null) return 0
        val siblings = mediaLinkDao.findByDirectoryId(video.directoryId)
        val supplementary = selectSupplementaryFiles(video, siblings)
        if (supplementary.isEmpty()) return 0
        mediaLinkDao.updateMetadataIds(
            supplementary.map { sib ->
                MediaLinkMetadataUpdate(
                    mediaLinkId = sib.id,
                    metadataId = metadataId,
                    rootMetadataId = rootMetadataId ?: metadataId,
                )
            },
        )
        return supplementary.size
    }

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
