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
package anystream.db

import anystream.models.*
import anystream.util.ObjectId
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Fills a test database with titles, files and positions. Titles are named by their id. */
class TestLibrary(
    private val db: DSLContext,
) {
    private val libraryDao = LibraryDao(db)
    private val metadataDao = MetadataDao(db)
    private val mediaLinkDao = MediaLinkDao(db)
    private val directories = mutableMapOf<MediaKind, Directory>()

    suspend fun addUser(name: String): UserId =
        UserDao(db).insertUser(createUserObject().copy(id = UserId(name), username = name), emptySet()).id

    suspend fun addMovie(
        id: String,
        hasFile: Boolean = true,
        minAge: Int? = null,
    ): MetadataId {
        val now = Clock.System.now()
        metadataDao.insertMetadata(
            Metadata(
                id = MetadataId(id),
                title = id,
                runtime = 100.minutes,
                createdAt = now,
                updatedAt = now,
                mediaKind = MediaKind.MOVIE,
                mediaType = MediaType.MOVIE,
                minAge = minAge,
            ),
        )
        if (hasFile) addFile(MetadataId(id))
        return MetadataId(id)
    }

    /** Episodes get ids like `show-s1e2`, seasons like `show-s1`. */
    suspend fun addShow(
        id: String,
        episodesBySeason: Map<Int, Int>,
        hasFile: (season: Int, episode: Int) -> Boolean = { _, _ -> true },
        airedAt: Instant? = null,
        minAge: Int? = null,
    ): MetadataId {
        val showId = MetadataId(id)
        val now = Clock.System.now()

        fun create(
            id: String,
            type: MediaType,
        ) = Metadata(MetadataId(id), title = id, createdAt = now, updatedAt = now, mediaKind = MediaKind.TV, mediaType = type)

        val seasons = episodesBySeason.keys.map { season ->
            create("$id-s$season", MediaType.TV_SEASON).copy(rootId = showId, parentId = showId, index = season)
        }
        val episodes = episodesBySeason.flatMap { (season, count) ->
            (1..count).map { number ->
                create("$id-s${season}e$number", MediaType.TV_EPISODE).copy(
                    rootId = showId,
                    parentId = MetadataId("$id-s$season"),
                    parentIndex = season,
                    index = number,
                    firstAvailableAt = airedAt,
                )
            }
        }
        metadataDao.insertMetadata(listOf(create(id, MediaType.TV_SHOW).copy(minAge = minAge)) + seasons + episodes)
        episodes.filter { hasFile(it.parentIndex!!, it.index!!) }.forEach { addFile(it.id, showId) }
        return showId
    }

    private suspend fun directory(kind: MediaKind): Directory =
        directories.getOrPut(kind) {
            libraryDao.insertDirectory(null, libraryDao.insertLibrary(kind).id, "/${kind.name.lowercase()}")
        }

    /** The library of all movies or all shows. */
    suspend fun libraryId(kind: MediaKind): LibraryId = checkNotNull(directory(kind).libraryId)

    /** Another directory for [addFile], in a library of its own. */
    suspend fun addDirectory(kind: MediaKind): Directory {
        val library = libraryDao.insertLibrary(kind)
        return libraryDao.insertDirectory(null, library.id, "/${library.id}")
    }

    /** Only episodes have a [rootId]. */
    suspend fun addFile(
        metadataId: MetadataId,
        rootId: MetadataId? = null,
        descriptor: Descriptor = Descriptor.VIDEO,
        directory: Directory? = null,
    ): MediaLinkId {
        val kind = if (rootId == null) MediaKind.MOVIE else MediaKind.TV
        val now = Clock.System.now()
        val id = MediaLinkId(ObjectId.next())
        mediaLinkDao.insertLink(
            MediaLink(
                id = id,
                metadataId = metadataId,
                rootMetadataId = rootId,
                directoryId = (directory ?: directory(kind)).id,
                filePath = "/media/$id",
                descriptor = descriptor,
                mediaKind = kind,
                type = MediaLinkType.LOCAL,
                createdAt = now,
                updatedAt = now,
            ),
        )
        return id
    }

    /** A file with several [episodeIds] of a show. */
    suspend fun addFile(
        episodeIds: List<MetadataId>,
        showId: MetadataId,
    ): MediaLinkId {
        val id = addFile(episodeIds.first(), showId)
        mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(id, episodeIds.first(), showId, episodeIds.drop(1)))
        return id
    }

    /** A trailer or the like of the movie or show [titleId], like the scanner adds it. */
    suspend fun addExtra(
        titleId: MetadataId,
        type: ExtraType = ExtraType.TRAILER,
    ): MediaLinkId {
        val id = addFile(titleId)
        mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(id, null, titleId))
        db.execute("UPDATE media_link SET extra_type = ?, file_path = ? WHERE id = ?", type.name, "/media/extra $id.mkv", id.value)
        return id
    }

    /** Stores a position in a title that takes 100 minutes. */
    suspend fun addPosition(
        userId: UserId,
        metadataId: MetadataId,
        position: Duration = 50.minutes,
        updatedAt: Instant = Clock.System.now(),
    ) {
        PlaybackStatesDao(db).insert(
            PlaybackState(
                id = PlaybackStateId(ObjectId.next()),
                mediaLinkId = mediaLinkDao.findByMetadataId(metadataId, ContentAccess.All).first().id,
                metadataId = metadataId,
                userId = userId,
                position = position,
                runtime = 100.minutes,
                createdAt = updatedAt,
                updatedAt = updatedAt,
            ),
        )
    }
}
