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

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.filename
import anystream.models.isDisc

/**
 * Associates SUBTITLE / IMAGE files with the metadata of the video they belong
 * to in the same directory. Subtitles can also be in a `Subs` directory next to
 * the video, or in a directory with the name of the video inside of that.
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
    private val subtitleDirectories = setOf("subs", "sub", "subtitles", "subtitle")
    private val tvParser = TvFileNameParser()

    /** Like `.en` and `.pt-BR.forced`. */
    private val LANGUAGE = Regex("""(\.[\p{L}-]{2,7}){1,2}$""")

    /**
     * Link the supplementary files that belong to [directoryId] to their videos,
     * replacing or clearing wrong links and leaving correct ones untouched.
     */
    suspend fun linkDirectory(
        libraryDao: LibraryDao,
        mediaLinkDao: MediaLinkDao,
        directoryId: DirectoryId,
    ) {
        val (videos, others) = mediaLinkDao
            .findByDirectoryId(directoryId)
            .partition { it.descriptor.isMediaFileLink() }
        if (videos.isEmpty()) {
            findVideoDirectory(libraryDao, directoryId)?.let { linkDirectory(libraryDao, mediaLinkDao, it) }
            return
        }
        val anyMatched = videos.any { it.metadataId != null || it.rootMetadataId != null }
        val nested = findSubtitleDirectories(libraryDao, directoryId)
            .flatMap { mediaLinkDao.findByDirectoryId(it.id) }
            .filter { it.descriptor == Descriptor.SUBTITLE }

        (others + nested).forEach { file ->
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

    /** The one that [directoryId] contains subtitles for, null when it isn't for subtitles. */
    private suspend fun findVideoDirectory(
        libraryDao: LibraryDao,
        directoryId: DirectoryId,
    ): DirectoryId? {
        val directory = libraryDao.fetchDirectory(directoryId) ?: return null
        val parentId = directory.parentId ?: return null
        if (directory.isForSubtitles()) return parentId
        return libraryDao.fetchDirectory(parentId)?.takeIf { it.isForSubtitles() }?.parentId
    }

    private suspend fun findSubtitleDirectories(
        libraryDao: LibraryDao,
        videoDirectoryId: DirectoryId,
    ): List<Directory> =
        libraryDao
            .fetchChildDirectories(videoDirectoryId)
            .filter { it.isForSubtitles() }
            .flatMap { listOf(it) + libraryDao.fetchChildDirectories(it.id) }

    private fun Directory.isForSubtitles(): Boolean = nameOf(filePath).lowercase() in subtitleDirectories

    private fun nameOf(path: String): String = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')

    /** Whether the name of [file] begins with the one of [video], like `Movie.en.srt` does with `Movie.mkv`. */
    internal fun isNamedAfter(
        file: MediaLink,
        video: MediaLink,
    ): Boolean = video.stem?.let { isSupplementaryName(it, file.filename, file.descriptor) } == true

    /** Visible for testing. */
    internal fun findVideo(
        file: MediaLink,
        videos: List<MediaLink>,
    ): MediaLink? {
        val named = videos
            .filter { isNamedAfter(file, it) }
            .maxWithOrNull(compareBy({ it.filename.substringBeforeLast('.').length }, { it.metadataId != null }))
        if (named != null) return named

        // Such as `Subs/Show.S01E01.1080p/2_English.srt`.
        val directories = file.filePath
            .orEmpty()
            .split('/', '\\')
            .dropLast(1)
        if (directories.dropLast(1).lastOrNull()?.lowercase() in subtitleDirectories) {
            videos.find { it.stem.equals(directories.last(), ignoreCase = true) }?.let { return it }
        }

        // Files of extras are named after them.
        val titleVideos = videos.filter { it.extraType == null }.ifEmpty { videos }
        val videoEpisodes = titleVideos.associateWith(::episodeOf)
        val episode = episodeOf(file)?.takeIf { named ->
            // Names like "02_English.srt" only count subtitles, unless the videos are named like that too.
            named.absoluteNumber == null ||
                videoEpisodes.values.any { it != null && (it.absoluteNumber != null || it.isSameAs(named)) }
        }
        val candidates = if (episode == null) {
            titleVideos
        } else {
            // Never fall back to a video of another episode, e.g. for a subtitle left behind by a deleted one.
            titleVideos.filter { videoEpisodes[it]?.isSameAs(episode) == true }.ifEmpty {
                titleVideos.takeIf { videoEpisodes.values.all { it == null } }.orEmpty()
            }
        }
        return candidates.firstOrNull()?.takeIf { first -> candidates.all { it.metadataId == first.metadataId } }
    }

    internal fun episodeOf(link: MediaLink): ParsedFileNameResult.Tv.EpisodeFile? {
        if (link.mediaKind != MediaKind.TV) return null
        val name = link.stem ?: return null
        return tvParser.parseFile(if (link.descriptor.isMediaFileLink()) name else name.replace(LANGUAGE, ""))
    }

    /** Names like `Show - 01 - Title` have no season number, which matches any season. */
    internal fun ParsedFileNameResult.Tv.EpisodeFile.isSameAs(other: ParsedFileNameResult.Tv.EpisodeFile): Boolean =
        airDate == other.airDate &&
            (episodeNumber ?: absoluteNumber) == other.run { episodeNumber ?: absoluteNumber } &&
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

    /** The name of a disc is the one of a folder. */
    private val MediaLink.stem: String? get() = if (isDisc) filename else stemOf(filename)

    private fun stemOf(filename: String): String? {
        val dot = filename.lastIndexOf('.')
        if (dot <= 0) return null
        return filename.substring(0, dot)
    }
}
