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

import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.MUSIC_FILE
import anystream.db.tables.references.MUSIC_TITLE
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.db.util.isWithinPath
import anystream.di.ServerScope
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.MediaField
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Duration

private val tagsJson = Json { ignoreUnknownKeys = true }

internal fun String.toMusicTags(): MusicTags = tagsJson.decodeFromString(this)

/** What is known about an audio file, from its tags or else from the names of its folders. */
@Serializable
data class MusicTags(
    val title: String,
    val artist: String,
    val album: String,
    /** Null when the tags don't tell. */
    val albumArtist: String? = null,
    /** Distinguishes releases with the same name. */
    val releaseId: String? = null,
    val disc: Int? = null,
    val number: Int? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val duration: Duration = Duration.ZERO,
    val hasPicture: Boolean = false,
)

data class MusicFile(
    val id: MediaLinkId,
    /** Of the album, without the folders for its discs. */
    val folder: String,
    /** The names that files of the same album have in common. */
    val album: String,
    /** What files by the same artist have in common, null when the tags name the artist of the album. */
    val artist: String?,
    /** Like [artist]. */
    val albumArtist: String,
    val tags: MusicTags,
)

/** An album or track to find by its [key], or to create. */
data class MusicTitle(
    val key: String,
    val type: MediaType,
    val title: String,
    val artist: String? = null,
    val rootId: MetadataId? = null,
    val parentId: MetadataId? = null,
    val disc: Int? = null,
    val number: Int? = null,
    val year: Int? = null,
    val duration: Duration? = null,
)

/** Which files belong to which albums and tracks. Has to be guarded by the caller. */
@SingleIn(ServerScope::class)
@Inject
class MusicFileDao(
    private val db: DSLContext,
) {
    suspend fun find(id: MediaLinkId): MusicFile? = find(MUSIC_FILE.MEDIA_LINK_ID.eq(id)).firstOrNull()

    /** The files of the album whose artist isn't named by their tags, but that belong to another one than [albumArtist]. */
    suspend fun findOthers(
        folder: String,
        album: String,
        albumArtist: String,
    ): List<MusicFile> =
        find(
            MUSIC_FILE.FOLDER.eq(folder),
            MUSIC_FILE.ALBUM.eq(album),
            MUSIC_FILE.ARTIST.isNotNull,
            MUSIC_FILE.ALBUM_ARTIST.ne(albumArtist),
        )

    suspend fun findByAlbum(albumId: MetadataId): List<MusicFile> =
        find(
            MUSIC_FILE.MEDIA_LINK_ID.`in`(
                select(MEDIA_LINK.ID)
                    .from(MEDIA_LINK)
                    .where(MEDIA_LINK.ROOT_METADATA_ID.eq(albumId), isPresent()),
            ),
        )

    private suspend fun find(vararg conditions: Condition): List<MusicFile> =
        db
            .selectFrom(MUSIC_FILE)
            .where(*conditions)
            .fetchAsync()
            .await()
            .map { row ->
                MusicFile(
                    id = row.mediaLinkId,
                    folder = row.folder,
                    album = row.album,
                    artist = row.artist,
                    albumArtist = row.albumArtist,
                    tags = row.tags.toMusicTags(),
                )
            }

    suspend fun findPath(id: MediaLinkId): String? =
        db
            .select(MEDIA_LINK.FILE_PATH)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(id))
            .awaitInto<String>()
            .singleOrNull()

    /** Up to two artists of an album whose tags don't name one for all of it. */
    suspend fun findArtists(
        folder: String,
        album: String,
        without: MediaLinkId? = null,
    ): List<String> =
        db
            .selectDistinct(MUSIC_FILE.ARTIST)
            .from(MUSIC_FILE)
            .where(
                MUSIC_FILE.FOLDER.eq(folder),
                MUSIC_FILE.ALBUM.eq(album),
                MUSIC_FILE.ARTIST.isNotNull,
                if (without == null) noCondition() else MUSIC_FILE.MEDIA_LINK_ID.ne(without),
            ).limit(2)
            .awaitInto()

    suspend fun save(file: MusicFile) {
        val record = db.newRecord(MUSIC_FILE).apply {
            mediaLinkId = file.id
            folder = file.folder
            album = file.album
            artist = file.artist
            albumArtist = file.albumArtist
            tags = tagsJson.encodeToString(file.tags)
        }
        db
            .insertInto(MUSIC_FILE)
            .set(record)
            .onConflict(MUSIC_FILE.MEDIA_LINK_ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** The row with the key of [title], which is created or gets its names. */
    suspend fun findOrCreate(title: MusicTitle): MetadataId {
        val existing = db
            .select(METADATA)
            .from(METADATA)
            .join(MUSIC_TITLE)
            .on(MUSIC_TITLE.METADATA_ID.eq(METADATA.ID))
            .where(MUSIC_TITLE.KEY.eq(title.key))
            .awaitInto<Metadata>()
            .singleOrNull()
        val now = Clock.System.now()
        if (existing != null) {
            update(existing.id, title)
            return existing.id
        }
        val new = Metadata(
            id = MetadataId(ObjectId.next()),
            rootId = title.rootId,
            parentId = title.parentId,
            title = title.title,
            originalTitle = title.artist,
            parentIndex = title.disc,
            index = title.number,
            firstAvailableAt = title.year?.let { LocalDate(it, 1, 1).atStartOfDayIn(TimeZone.UTC) },
            runtime = title.duration,
            createdAt = now,
            updatedAt = now,
            mediaKind = MediaKind.MUSIC,
            mediaType = title.type,
        )
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.insertInto(METADATA).set(MetadataRecord(new)).awaitFirstOrNull()
            tx
                .insertInto(MUSIC_TITLE)
                .set(MUSIC_TITLE.METADATA_ID, new.id)
                .set(MUSIC_TITLE.KEY, title.key)
                .awaitFirstOrNull()
        }
        return new.id
    }

    /** What a user has entered or chosen stays. */
    private suspend fun update(
        id: MetadataId,
        title: MusicTitle,
    ) = withContext(Dispatchers.IO) {
        db.transaction { configuration ->
            val tx = DSL.using(configuration)
            val row = tx.fetchOne(METADATA, METADATA.ID.eq(id)) ?: return@transaction
            val before = row.intoMap()
            val values = when (title.type) {
                MediaType.MUSIC_ALBUM -> {
                    listOfNotNull(
                        MediaField.TITLE to title.title,
                        MediaField.ARTIST to title.artist,
                        title.year?.let { MediaField.YEAR to it.toString() },
                    ).toMap()
                }

                MediaType.MUSIC_TRACK -> {
                    mapOf(
                        MediaField.TITLE to title.title,
                        MediaField.ARTIST to title.artist,
                        MediaField.DISC_NUMBER to title.disc?.toString(),
                        MediaField.TRACK_NUMBER to title.number?.toString(),
                    )
                }

                else -> {
                    mapOf(MediaField.TITLE to title.title)
                }
            }
            if (title.type != MediaType.MUSIC_ALBUM || !tx.isMatchChosen(id)) tx.storeMusicFields(row, tx.withoutLocked(id, values))
            title.duration?.let { row.runtime = it }
            if (row.intoMap() != before) {
                row.updatedAt = Clock.System.now()
                row.update()
            }
        }
    }

    /** Keeps the album and everything that users did with it when its files are by [artistId] from now on. */
    suspend fun changeArtist(
        albumId: MetadataId,
        artistId: MetadataId,
    ): Boolean =
        withContext(Dispatchers.IO) {
            db.transactionResult { configuration -> DSL.using(configuration).changeOwnArtist(albumId, artistId) }
        }

    /** Of an artist, or of the artist of an album, which a user can have changed. */
    suspend fun findArtistName(id: MetadataId): String? =
        db
            .select(METADATA.MEDIA_TYPE, METADATA.TITLE, METADATA.ORIGINAL_TITLE)
            .from(METADATA)
            .where(METADATA.ID.eq(id))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.let { (type, title, artist) -> if (type == MediaType.MUSIC_ARTIST) title else artist }

    /** Adds what another file of the album tells. */
    suspend fun addGenres(
        albumId: MetadataId,
        names: Collection<String>,
    ) {
        if (names.isEmpty()) return
        withContext(Dispatchers.IO) {
            db.transaction { configuration ->
                val tx = DSL.using(configuration)
                // The user's own ones aren't what the files tell.
                val known = if (MediaField.GENRES in tx.findLockedFields(albumId)) {
                    tx.findProviderValue(albumId, MediaField.GENRES).fromStoredNames()
                } else {
                    tx.findGenreNames(albumId)
                }
                val all = (known + names).distinctBy(String::lowercase)
                if (all.size > known.size) {
                    tx.withoutLocked(albumId, mapOf(MediaField.GENRES to all.toStoredNames())).values.forEach { _ ->
                        tx.setGenres(albumId, all)
                    }
                }
            }
        }
    }

    /** Removes a track that no file is left of, also its album and artist when they have nothing else. */
    suspend fun removeUnused(
        trackId: MetadataId,
        albumId: MetadataId,
    ) {
        if (db.fetchCountAsync(MEDIA_LINK, MEDIA_LINK.METADATA_ID.eq(trackId)) == 0) delete(trackId)
        if (db.fetchCountAsync(MEDIA_LINK, MEDIA_LINK.ROOT_METADATA_ID.eq(albumId)) > 0) return
        withContext(Dispatchers.IO) {
            db.transaction { configuration ->
                val tx = DSL.using(configuration)
                val album = tx.fetchOne(METADATA, METADATA.ID.eq(albumId), METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ALBUM))
                val artistIds = listOfNotNull(album?.parentId, tx.findOwnArtistId(albumId)).distinct()
                if (album != null) tx.deleteFrom(METADATA).where(METADATA.ID.eq(albumId)).execute()
                artistIds.forEach { tx.deleteUnusedArtist(it) }
            }
        }
    }

    private suspend fun delete(id: MetadataId) {
        db.deleteFrom(METADATA).where(METADATA.ID.eq(id), METADATA.MEDIA_KIND.eq(MediaKind.MUSIC)).awaitFirstOrNull()
    }

    /** The version of the file that the cover was read from. */
    suspend fun findCover(albumId: MetadataId): String? =
        db
            .select(MUSIC_TITLE.COVER)
            .from(MUSIC_TITLE)
            .where(MUSIC_TITLE.METADATA_ID.eq(albumId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    /** False when another one has replaced [old] meanwhile. */
    suspend fun replaceCover(
        albumId: MetadataId,
        old: String?,
        new: String?,
    ): Boolean =
        db
            .update(MUSIC_TITLE)
            .set(MUSIC_TITLE.COVER, new)
            .where(MUSIC_TITLE.METADATA_ID.eq(albumId), MUSIC_TITLE.COVER.isNotDistinctFrom(old))
            .awaitFirstOrNull() == 1

    /** The folders with files of an album at or below [path], and their albums. */
    suspend fun findAlbumFolders(path: String): List<Pair<String, MetadataId>> =
        db
            .selectDistinct(MUSIC_FILE.FOLDER, MEDIA_LINK.ROOT_METADATA_ID)
            .from(MUSIC_FILE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MUSIC_FILE.MEDIA_LINK_ID))
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(path), MEDIA_LINK.ROOT_METADATA_ID.isNotNull, isPresent())
            .fetchAsync()
            .await()
            .map { (folder, albumId) -> folder!! to albumId!! }
}
