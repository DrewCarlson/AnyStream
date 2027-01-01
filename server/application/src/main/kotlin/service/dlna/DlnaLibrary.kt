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
package anystream.service.dlna

import anystream.db.DownloadedSubtitleDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlayableTitlesDao
import anystream.db.PreparedVersionDao
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.StreamEncoding
import anystream.models.fileExtension
import anystream.models.seasonLabel
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.Condition

internal const val ROOT_ID = "0"
private const val LIBRARY_PREFIX = "library-"
private const val TITLE_PREFIX = "title-"

/** TVs ask again for what is missing, and some want everything at once. */
private const val MAX_PAGE_SIZE = 200

private val LIBRARY_TYPES = mapOf(
    MediaKind.MOVIE to MediaType.MOVIE,
    MediaKind.TV to MediaType.TV_SHOW,
)

/** Those that are converted without ffmpeg. */
private val SUBTITLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")

/** An entry of a list on the TV. */
internal sealed interface DlnaObject {
    val id: String
    val parentId: String
    val title: String

    /** Whose picture is shown. */
    val metadata: Metadata?
}

internal class DlnaFolder(
    override val id: String,
    override val parentId: String,
    override val title: String,
    override val metadata: Metadata? = null,
    val isSearchable: Boolean = false,
) : DlnaObject

/** A movie or an episode. */
internal class DlnaVideo(
    override val id: String,
    override val parentId: String,
    override val title: String,
    override val metadata: Metadata,
    val file: MediaLink,
    val streams: List<StreamEncoding>,
    val hasSubtitles: Boolean,
    /** Whether it can be converted without encoding the video. */
    val isPrepared: Boolean,
) : DlnaObject

internal class DlnaPage(
    val objects: List<DlnaObject>,
    val total: Int,
)

/** The libraries as folders, with the movies or the shows, their seasons and episodes in them. */
@SingleIn(ServerScope::class)
@Inject
class DlnaLibrary(
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val playableTitlesDao: PlayableTitlesDao,
    private val preparedVersionDao: PreparedVersionDao,
    private val downloadedSubtitleDao: DownloadedSubtitleDao,
) {
    /** Null when there is nothing with this id that [viewer] can see. */
    internal suspend fun find(
        id: String,
        viewer: DlnaViewer,
    ): DlnaObject? {
        if (id == ROOT_ID) return DlnaFolder(ROOT_ID, parentId = "-1", title = "AnyStream", isSearchable = true)
        findLibrary(id, viewer)?.let { return it.toFolder() }
        val metadata = findTitle(id, viewer) ?: return null
        return createObjects(listOf(metadata), findParentId(metadata, viewer) ?: return null, viewer).singleOrNull()
    }

    /** What is in the folder [id], null when there is no such folder. */
    internal suspend fun findChildren(
        id: String,
        viewer: DlnaViewer,
        offset: Int,
        limit: Int,
    ): DlnaPage? {
        if (id == ROOT_ID) {
            return libraryDao
                .all()
                .filter { it.isVisible(viewer) }
                .sortedWith(compareBy({ it.mediaKind }, { it.name.lowercase() }, { it.id.value }))
                .page(offset, limit) { page -> page.map { it.toFolder() } }
        }
        val library = findLibrary(id, viewer)
        if (library != null) {
            return metadataDao
                .findLibraryTitles(LIBRARY_TYPES.getValue(library.mediaKind), library.id, viewer.access)
                .page(offset, limit) { page ->
                    val titles = metadataDao.findAllByIds(page.map { it.id }).associateBy(Metadata::id)
                    createObjects(page.mapNotNull { titles[it.id] }, id, viewer)
                }
        }
        val parent = findTitle(id, viewer) ?: return null
        val children = when (parent.mediaType) {
            MediaType.TV_SHOW -> findSeasons(parent.id, viewer)

            MediaType.TV_SEASON -> findEpisodes(parent.id, viewer)

            MediaType.MOVIE, MediaType.TV_EPISODE -> return null

            // TVs only get videos.
            MediaType.MUSIC_ARTIST, MediaType.MUSIC_ALBUM, MediaType.MUSIC_TRACK, MediaType.AUDIOBOOK, MediaType.BOOK -> return null
        }
        return children.page(offset, limit) { createObjects(it, id, viewer) }
    }

    /** What matches [condition] in [folderId] and the folders in it, null when there is no such folder. */
    internal suspend fun search(
        folderId: String,
        condition: Condition,
        viewer: DlnaViewer,
        offset: Int,
        limit: Int,
    ): DlnaPage? {
        val library = findLibrary(folderId, viewer)
        // Nobody searches in a single show.
        if (folderId != ROOT_ID && library == null) return null
        val page = playableTitlesDao.find(condition, viewer.access, library?.id, offset, pageSize(limit))
        val parentIds = page.titles.associate { it.id to findParentId(it, viewer) }
        val objects = page.titles
            .groupBy { parentIds[it.id] }
            .flatMap { (parentId, titles) -> parentId?.let { createObjects(titles, it, viewer) }.orEmpty() }
            .associateBy(DlnaObject::id)
        return DlnaPage(page.titles.mapNotNull { objects[TITLE_PREFIX + it.id.value] }, page.total)
    }

    private suspend fun findLibrary(
        id: String,
        viewer: DlnaViewer,
    ): Library? {
        val libraryId = id.removePrefix(LIBRARY_PREFIX).takeIf { it != id } ?: return null
        return libraryDao.fetchLibrary(LibraryId(libraryId))?.takeIf { it.isVisible(viewer) }
    }

    private fun Library.isVisible(viewer: DlnaViewer): Boolean = mediaKind in LIBRARY_TYPES && viewer.access.allowsLibrary(id)

    private fun Library.toFolder() = DlnaFolder(LIBRARY_PREFIX + id.value, ROOT_ID, name, isSearchable = true)

    private suspend fun findTitle(
        id: String,
        viewer: DlnaViewer,
    ): Metadata? {
        val metadataId = id.removePrefix(TITLE_PREFIX).takeIf { it != id } ?: return null
        return metadataDao.find(MetadataId(metadataId), viewer.access)
    }

    private suspend fun findParentId(
        metadata: Metadata,
        viewer: DlnaViewer,
    ): String? =
        metadata.parentId?.let { TITLE_PREFIX + it.value }
            ?: mediaLinkDao.findLibraryId(metadata.id, viewer.access)?.let { LIBRARY_PREFIX + it.value }

    /** Specials are the last one. */
    private suspend fun findSeasons(
        showId: MetadataId,
        viewer: DlnaViewer,
    ): List<Metadata> {
        val episodes = metadataDao.findAllByRootIdAndType(showId, MediaType.TV_EPISODE)
        val seasonIds = playable(episodes, viewer).map { it.parentId }.toSet()
        return metadataDao
            .findAllByParentIdAndType(showId, MediaType.TV_SEASON)
            .filter { it.id in seasonIds }
            .sortedWith(compareBy({ it.index == 0 }, { it.index }))
    }

    private suspend fun findEpisodes(
        seasonId: MetadataId,
        viewer: DlnaViewer,
    ): List<Metadata> = playable(metadataDao.findAllByParentIdAndType(seasonId, MediaType.TV_EPISODE), viewer).sortedBy { it.index }

    private suspend fun playable(
        episodes: List<Metadata>,
        viewer: DlnaViewer,
    ): List<Metadata> {
        val ids = mediaLinkDao
            .findByMetadataIds(episodes.map(Metadata::id), viewer.access)
            .filter { it.descriptor == Descriptor.VIDEO }
            .map(MediaLink::metadataId)
            .toSet()
        return episodes.filter { it.id in ids }
    }

    /** Movies and episodes without a file are left out. */
    private suspend fun createObjects(
        titles: List<Metadata>,
        parentId: String,
        viewer: DlnaViewer,
    ): List<DlnaObject> {
        val videoIds = titles
            .filter { it.mediaType == MediaType.MOVIE || it.mediaType == MediaType.TV_EPISODE }
            .map(Metadata::id)
        val links = mediaLinkDao.findByMetadataIds(videoIds, viewer.access)
        val files = mediaLinkDao
            .inPlayingOrder(links.filter { it.descriptor == Descriptor.VIDEO }, viewer.id)
            .distinctBy(MediaLink::metadataId)
            .associateBy(MediaLink::metadataId)
        val streams = mediaLinkDao.findStreamEncodings(files.values.map(MediaLink::id))
        val subtitled = links
            .filter { it.isSubtitle }
            .map(MediaLink::metadataId)
            .toSet()
        val fileIds = files.values.map(MediaLink::id)
        val prepared = preparedVersionDao.findPrepared(fileIds)
        val downloaded = downloadedSubtitleDao.findSubtitled(fileIds)
        return titles.mapNotNull { metadata ->
            val id = TITLE_PREFIX + metadata.id.value
            val file = files[metadata.id]
            when (metadata.mediaType) {
                MediaType.TV_SHOW, MediaType.TV_SEASON -> {
                    DlnaFolder(id, parentId, metadata.shownTitle, metadata)
                }

                MediaType.MOVIE, MediaType.TV_EPISODE -> {
                    file?.let {
                        DlnaVideo(
                            id = id,
                            parentId = parentId,
                            title = metadata.shownTitle,
                            metadata = metadata,
                            file = it,
                            streams = streams[it.id].orEmpty(),
                            hasSubtitles = metadata.id in subtitled || it.id in downloaded,
                            isPrepared = it.id in prepared,
                        )
                    }
                }

                MediaType.MUSIC_ARTIST, MediaType.MUSIC_ALBUM, MediaType.MUSIC_TRACK, MediaType.AUDIOBOOK, MediaType.BOOK -> {
                    null
                }
            }
        }
    }

    /** Whether there is a file next to [file] or one from an online provider. */
    internal suspend fun hasSubtitles(
        file: MediaLink,
        viewer: DlnaViewer,
    ): Boolean {
        val titleId = file.metadataId ?: return false
        return mediaLinkDao.findByMetadataId(titleId, viewer.access).any { it.isSubtitle } ||
            downloadedSubtitleDao.find(file.id).isNotEmpty()
    }

    private val MediaLink.isSubtitle: Boolean
        get() = descriptor == Descriptor.SUBTITLE && fileExtension?.lowercase() in SUBTITLE_EXTENSIONS

    private val Metadata.shownTitle: String
        get() {
            val title = title.orEmpty()
            return when (mediaType) {
                MediaType.TV_SEASON -> index?.let { seasonLabel(it, title) } ?: title.ifBlank { "Season" }
                MediaType.TV_EPISODE -> if (index == null) title else "$index. ${title.ifBlank { "Episode $index" }}"
                else -> title
            }
        }
}

/** @param limit of the TV, 0 for all. */
private fun pageSize(limit: Int): Int = if (limit == 0) MAX_PAGE_SIZE else limit.coerceAtMost(MAX_PAGE_SIZE)

private inline fun <T> List<T>.page(
    offset: Int,
    limit: Int,
    create: (List<T>) -> List<DlnaObject>,
): DlnaPage = DlnaPage(create(drop(offset).take(pageSize(limit))), size)
