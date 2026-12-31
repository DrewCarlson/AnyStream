/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_IMAGE
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LifecycleState
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.UserId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicArtist
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicArtistsResponse
import anystream.models.api.MusicTrack
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import kotlin.time.Duration

/** Artists with an album that the user can see, in [libraryId] or in any library. */
internal fun playableArtistIds(
    access: ContentAccess,
    libraryId: LibraryId? = null,
): Select<Record1<MetadataId?>> {
    val album = METADATA.`as`("playable_album")
    return select(album.PARENT_ID)
        .from(album)
        .where(album.MEDIA_TYPE.eq(MediaType.MUSIC_ALBUM), album.ID.`in`(playableTitleIds(access, libraryId)))
}

/** Whether there is a cover for the title of a query of [METADATA]. */
internal fun hasPoster() =
    field(
        exists(
            selectOne()
                .from(METADATA_IMAGE)
                .where(METADATA_IMAGE.METADATA_ID.eq(METADATA.ID.coerce(METADATA_IMAGE.METADATA_ID)))
                .and(METADATA_IMAGE.IMAGE_TYPE.eq(ImageType.POSTER.name)),
        ),
    )

private val ALBUM_ORDER = compareBy(nullsFirst(), MusicTrack::disc).thenBy(nullsLast()) { it.number }.thenBy { it.title.toSortText() }

/** @param limit 0 for all after [offset]. */
internal fun <T> List<T>.page(
    limit: Int,
    offset: Int,
): List<T> = drop(offset).take(if (limit == 0) size else limit)

/** The artists, albums and tracks with a file to play that a user can see. */
@SingleIn(ServerScope::class)
@Inject
class MusicDao(
    private val db: DSLContext,
    private val metadataDao: MetadataDao,
    private val tagsDao: TagsDao,
    private val mediaLinkDao: MediaLinkDao,
) {
    private val ratingDao = UserRatingDao(db)

    /** @param limit 0 for all albums after [offset]. */
    suspend fun findAlbums(
        libraryId: LibraryId,
        access: ContentAccess,
        query: LibraryQuery = LibraryQuery(),
        limit: Int = 0,
        offset: Int = 0,
    ): MusicAlbumsResponse {
        val titles = metadataDao.findLibraryTitles(MediaType.MUSIC_ALBUM, libraryId, access, query)
        return MusicAlbumsResponse(
            albums = findAlbumsById(titles.page(limit, offset).map(LibraryTitle::id)),
            total = titles.size,
        )
    }

    /** From A to Z, or from Z to A when [descending]. */
    suspend fun findArtists(
        libraryId: LibraryId,
        access: ContentAccess,
        descending: Boolean = false,
        limit: Int = 0,
        offset: Int = 0,
    ): MusicArtistsResponse {
        val names = db
            .select(METADATA.ID, METADATA.TITLE, METADATA.SORT_TITLE)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ARTIST), METADATA.ID.`in`(playableArtistIds(access, libraryId)))
            .fetchAsync()
            .await()
            .map { (id, name, sortName) -> id!! to (sortName?.ifBlank { null } ?: name.orEmpty()).toSortText() }
        val byName = compareBy<Pair<MetadataId, String>>({ it.second }, { it.first.value })
        val sorted = names.sortedWith(if (descending) byName.reversed() else byName)
        return MusicArtistsResponse(
            artists = findArtistsById(sorted.page(limit, offset).map { it.first }, access),
            total = sorted.size,
        )
    }

    /** Null when the user can't see it. */
    suspend fun findArtist(
        artistId: MetadataId,
        access: ContentAccess,
    ): MusicArtistResponse? {
        val albums = findAlbums(METADATA.PARENT_ID.eq(artistId).and(hasTitleFile(access)))
            .sortedWith(compareByDescending<MusicAlbum, Int?>(nullsFirst()) { it.year }.thenBy { it.title.toSortText() })
        val artist = findArtistsById(listOf(artistId), access).firstOrNull() ?: return null
        val libraryId = albums.firstOrNull()?.let { mediaLinkDao.findLibraryId(it.id, access) }
        return MusicArtistResponse(artist, albums, libraryId, findOwnPictures(listOf(artistId))[artistId], findOverview(artistId))
    }

    /** Null when the user can't see it. */
    suspend fun findAlbum(
        albumId: MetadataId,
        access: ContentAccess,
        userId: UserId? = null,
    ): MusicAlbumResponse? {
        val album = findAlbumsById(listOf(albumId)).firstOrNull() ?: return null
        val tracks = findTracks(METADATA.PARENT_ID.eq(albumId), access)
            .sortedWith(ALBUM_ORDER)
        if (tracks.isEmpty()) return null
        return MusicAlbumResponse(
            album = album,
            tracks = tracks,
            genres = tagsDao.findGenresForMetadata(albumId).sortedBy { it.name.lowercase() },
            libraryId = mediaLinkDao.findLibraryId(albumId, access),
            overview = findOverview(albumId),
            personalRating = userId?.let { PersonalRating(ratingDao.find(it, albumId)) },
            averageRating = ratingDao.findAverage(albumId),
        )
    }

    private suspend fun findOverview(id: MetadataId): String? = metadataDao.find(id)?.overview?.ifBlank { null }

    suspend fun findRecentAlbums(
        limit: Int,
        access: ContentAccess,
    ): List<MusicAlbum> = findAlbumsById(metadataDao.findRecentlyAdded(MediaType.MUSIC_ALBUM, limit, access).map { it.id })

    /** Any title, null when the user can't see it. Artists have no files of their own, but are visible with one of their albums. */
    suspend fun findTitle(
        id: MetadataId,
        access: ContentAccess,
    ): Metadata? =
        metadataDao.find(id, access)
            ?: metadataDao
                .find(id)
                ?.takeIf { it.mediaType == MediaType.MUSIC_ARTIST && findArtistsById(listOf(id), access).isNotEmpty() }

    /** In the order of [ids], those that don't exist are left out. */
    suspend fun findArtistsById(
        ids: List<MetadataId>,
        access: ContentAccess,
    ): List<MusicArtist> {
        if (ids.isEmpty()) return emptyList()
        val albums = findAlbums(METADATA.PARENT_ID.`in`(ids).and(hasTitleFile(access))).groupBy(MusicAlbum::artistId)
        val pictures = findOwnPictures(ids)
        return ids.mapNotNull { id ->
            val ownAlbums = albums[id] ?: return@mapNotNull null
            val cover = ownAlbums.filter { it.coverId != null }.maxWithOrNull(compareBy(nullsFirst()) { it.year })
            MusicArtist(id, ownAlbums.first().artist, ownAlbums.size, if (id in pictures) id else cover?.coverId)
        }
    }

    /** The artists with a picture that was found or that somebody chose for them, and its credit. */
    private suspend fun findOwnPictures(artistIds: List<MetadataId>): Map<MetadataId, String?> =
        db
            .select(METADATA_IMAGE.METADATA_ID, METADATA_IMAGE.CREDIT)
            .from(METADATA_IMAGE)
            .where(
                METADATA_IMAGE.METADATA_ID.`in`(artistIds),
                METADATA_IMAGE.IMAGE_TYPE.eq(ImageType.POSTER.name),
                METADATA_IMAGE.SELECTED.isTrue.or(METADATA_IMAGE.SOURCE.eq("wire")),
            ).orderBy(METADATA_IMAGE.SELECTED)
            .fetchAsync()
            .await()
            .associate { (id, credit) -> id!! to credit }

    /** In the order of [ids], those that don't exist are left out. */
    suspend fun findAlbumsById(ids: List<MetadataId>): List<MusicAlbum> {
        if (ids.isEmpty()) return emptyList()
        val albums = findAlbums(METADATA.ID.`in`(ids)).associateBy(MusicAlbum::id)
        return ids.mapNotNull(albums::get)
    }

    /** In the order of [ids], those that can't be played are left out. */
    suspend fun findTracksById(
        ids: List<MetadataId>,
        access: ContentAccess,
    ): List<MusicTrack> {
        if (ids.isEmpty()) return emptyList()
        val tracks = findTracks(METADATA.ID.`in`(ids), access).associateBy(MusicTrack::id)
        return ids.mapNotNull(tracks::get)
    }

    /** A track, or those of an album or artist in the order of their pages. Empty for anything else. */
    suspend fun findTracksOf(
        id: MetadataId,
        access: ContentAccess,
    ): List<MusicTrack> {
        val albumIds = findArtist(id, access)?.albums?.map(MusicAlbum::id) ?: listOf(id)
        return findTracks(METADATA.ID.eq(id).or(METADATA.PARENT_ID.`in`(albumIds)), access)
            .sortedWith(compareBy<MusicTrack> { albumIds.indexOf(it.albumId) }.then(ALBUM_ORDER))
    }

    /** In no particular order. */
    suspend fun findTracksOfAlbums(
        albumIds: Collection<MetadataId>,
        access: ContentAccess,
    ): List<MusicTrack> = findTracks(METADATA.PARENT_ID.`in`(albumIds), access)

    private suspend fun findAlbums(condition: Condition): List<MusicAlbum> {
        val artist = METADATA.`as`("artist")
        val hasCover = hasPoster()
        return db
            .select(METADATA.ID, METADATA.TITLE, METADATA.FIRST_AVAILABLE_AT, artist.ID, artist.TITLE, hasCover)
            .from(METADATA)
            .join(artist)
            .on(artist.ID.eq(METADATA.PARENT_ID))
            .where(METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ALBUM), condition)
            .fetchAsync()
            .await()
            .map { (id, title, releasedAt, artistId, artistName, isCovered) ->
                MusicAlbum(
                    id = id!!,
                    title = title.orEmpty(),
                    artistId = artistId!!,
                    artist = artistName.orEmpty(),
                    year = releasedAt?.toLocalDateTime(TimeZone.UTC)?.year,
                    coverId = id.takeIf { isCovered },
                )
            }
    }

    private suspend fun findTracks(
        condition: Condition,
        access: ContentAccess,
    ): List<MusicTrack> {
        val files = db
            .select(METADATA.ID, MEDIA_LINK.ID, MEDIA_LINK.LIFECYCLE_STATE, MEDIA_LINK.SIZE_BYTES)
            .from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .where(
                METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_TRACK),
                condition,
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                isPresent(),
                access.allowsFile(),
            ).fetchAsync()
            .await()
            .groupBy { it.value1()!! }
            // The largest one has the best quality, those that are still processed may not work yet.
            .mapValues { (_, files) ->
                files
                    .maxWith(compareBy({ it.value3() == LifecycleState.READY.name }, { it.value4() ?: 0 }))
                    .value2()!!
            }
        val tracks = db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                METADATA.ORIGINAL_TITLE,
                METADATA.PARENT_ID,
                METADATA.PARENT_INDEX,
                METADATA.INDEX,
                METADATA.RUNTIME,
            ).from(METADATA)
            .where(METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_TRACK), condition)
            .fetchAsync()
            .await()
        val albums = findAlbumsById(tracks.map { it.value4()!! }.distinct()).associateBy(MusicAlbum::id)
        val loudness = db.findLoudness(albums.keys)
        return tracks.mapNotNull { (id, title, artist, albumId, disc, number, duration) ->
            val album = albums[albumId] ?: return@mapNotNull null
            val mediaLinkId = files[id] ?: return@mapNotNull null
            MusicTrack(
                id = id!!,
                title = title.orEmpty(),
                artist = artist ?: album.artist,
                albumId = album.id,
                album = album.title,
                disc = disc,
                number = number,
                duration = duration ?: Duration.ZERO,
                mediaLinkId = mediaLinkId,
                coverId = album.coverId,
                loudness = loudness[mediaLinkId],
            )
        }
    }
}
