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
import anystream.models.api.BookFormat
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

    suspend fun addUser(
        name: String,
        permissions: Set<Permission> = emptySet(),
    ): UserId = UserDao(db).insertUser(createUserObject().copy(id = UserId(name), username = name), permissions).id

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

    /** Tracks get ids like `album-1`. The artist is created with the first album. */
    suspend fun addAlbum(
        id: String,
        artist: String = "$id-artist",
        tracks: Int = 1,
        directory: Directory? = null,
        minAge: Int? = null,
        year: Int? = null,
    ): MetadataId {
        val now = Clock.System.now()

        fun create(
            id: String,
            type: MediaType,
        ) = Metadata(MetadataId(id), title = id, createdAt = now, updatedAt = now, mediaKind = MediaKind.MUSIC, mediaType = type)
        val album = create(id, MediaType.MUSIC_ALBUM).copy(
            parentId = MetadataId(artist),
            originalTitle = artist,
            minAge = minAge,
            firstAvailableAt = year?.let { Instant.parse("$it-01-01T00:00:00Z") },
        )
        if (metadataDao.find(MetadataId(artist)) == null) metadataDao.insertMetadata(create(artist, MediaType.MUSIC_ARTIST))
        metadataDao.insertMetadata(album)
        repeat(tracks) { index ->
            val track = create("$id-${index + 1}", MediaType.MUSIC_TRACK)
            metadataDao.insertMetadata(track.copy(rootId = album.id, parentId = album.id, index = index + 1, runtime = 3.minutes))
            addFile(track.id, album.id, Descriptor.AUDIO, directory ?: directory(MediaKind.MUSIC), MediaKind.MUSIC)
        }
        return album.id
    }

    /** Its files take an hour each, their titles are the numbers from 1. */
    suspend fun addAudiobook(
        id: String,
        files: Int = 1,
        directory: Directory? = null,
        minAge: Int? = null,
        tags: AudiobookTags = AudiobookTags(title = id, authors = listOf("$id-author")),
    ): MetadataId {
        val bookId = MetadataId(id)
        val now = Clock.System.now()
        metadataDao.insertMetadata(
            Metadata(
                id = bookId,
                title = id,
                createdAt = now,
                updatedAt = now,
                mediaKind = MediaKind.AUDIOBOOK,
                mediaType = MediaType.AUDIOBOOK,
                minAge = minAge,
            ),
        )
        db.execute("INSERT INTO audiobook_title (metadata_id, key, authors, narrators) VALUES (?, ?, '[]', '[]')", id, id)
        val dao = AudiobookFileDao(db)
        val added = (1..files).map { number ->
            val fileId = addFile(bookId, null, Descriptor.AUDIO, directory ?: directory(MediaKind.AUDIOBOOK), MediaKind.AUDIOBOOK)
            AudiobookFile(fileId, "/media/$fileId", tags.copy(chapter = "$number", number = number, duration = 60.minutes))
        }
        added.forEach { dao.save(it) }
        dao.update(bookId, added)
        return bookId
    }

    /** The title is the [id]. */
    suspend fun addBook(
        id: String,
        author: String? = "$id-author",
        series: String? = null,
        number: String? = null,
        format: BookFormat = BookFormat.EPUB,
        length: Int = 10,
        minAge: Int? = null,
    ): MetadataId {
        val now = Clock.System.now()
        metadataDao.insertMetadata(
            Metadata(
                id = MetadataId(id),
                title = id,
                originalTitle = author,
                minAge = minAge,
                createdAt = now,
                updatedAt = now,
                mediaKind = MediaKind.BOOK,
                mediaType = MediaType.BOOK,
            ),
        )
        db.execute("INSERT INTO book_title (metadata_id, key, series, series_number) VALUES (?, ?, ?, ?)", id, id, series, number)
        addBookFile(MetadataId(id), format, length)
        return MetadataId(id)
    }

    suspend fun addBookFile(
        bookId: MetadataId,
        format: BookFormat,
        length: Int = 10,
    ): MediaLinkId {
        val file = addFile(bookId, descriptor = Descriptor.BOOK, kind = MediaKind.BOOK)
        BookFileDao(db).save(file, BookInfo(format, bookId.value, length = length))
        return file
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

    /** Only episodes and tracks have a [rootId]. */
    suspend fun addFile(
        metadataId: MetadataId,
        rootId: MetadataId? = null,
        descriptor: Descriptor = Descriptor.VIDEO,
        directory: Directory? = null,
        kind: MediaKind = if (rootId == null) MediaKind.MOVIE else MediaKind.TV,
    ): MediaLinkId {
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
