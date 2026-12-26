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

import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.MUSIC_FILE
import anystream.db.tables.references.MUSIC_TITLE
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.MediaField
import anystream.util.ObjectId
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import org.jooq.DSLContext
import java.text.Normalizer
import kotlin.time.Clock

private val WHITESPACE = Regex("\\s+")

/** Names are written differently, even in the files of one album. */
fun normalizeName(name: String): String =
    Normalizer
        .normalize(name, Normalizer.Form.NFKC)
        .trim()
        .lowercase()
        .replace('\u2019', '\'')
        .replace(WHITESPACE, " ")

/** What is stored of the fields that only music has, empty for other titles. */
fun DSLContext.findMusicFields(title: MetadataRecord): Map<MediaField, String?> =
    when (title.mediaType) {
        MediaType.MUSIC_ALBUM -> {
            mapOf(
                MediaField.ARTIST to title.originalTitle,
                MediaField.YEAR to title.firstAvailableAt?.run { toLocalDateTime(TimeZone.UTC).year.toString() },
                MediaField.GENRES to findGenreNames(title.id).toStoredNames(),
            )
        }

        MediaType.MUSIC_TRACK -> {
            mapOf(
                MediaField.ARTIST to title.originalTitle,
                MediaField.DISC_NUMBER to title.parentIndex?.toString(),
                MediaField.TRACK_NUMBER to title.index?.toString(),
            )
        }

        else -> {
            emptyMap()
        }
    }

/**
 * Changes the [values] of music the way [findMusicFields] has them, also the title. The [row] itself still has to be updated.
 * Albums and tracks that have the name of their artist from [row] get the new one.
 */
fun DSLContext.storeMusicFields(
    row: MetadataRecord,
    values: Map<MediaField, String?>,
) {
    if (row.mediaKind != MediaKind.MUSIC) return
    values.forEach { (field, value) ->
        when (field) {
            MediaField.ARTIST -> {
                if (row.mediaType != MediaType.MUSIC_ALBUM) {
                    row.originalTitle = value
                } else if (value != null && value != row.originalTitle) {
                    moveAlbum(row, value)
                    renameArtist(row.id, row.originalTitle)
                }
            }

            MediaField.YEAR -> {
                row.firstAvailableAt = value?.let { LocalDate(it.toInt(), 1, 1).atStartOfDayIn(TimeZone.UTC) }
            }

            MediaField.GENRES -> {
                setGenres(row.id, value.fromStoredNames())
            }

            MediaField.DISC_NUMBER -> {
                row.parentIndex = value?.toInt()
            }

            MediaField.TRACK_NUMBER -> {
                row.index = value?.toInt()
            }

            MediaField.TITLE -> {
                row.title = value.orEmpty()
                if (row.mediaType == MediaType.MUSIC_ARTIST) renameAlbumsOf(row)
            }

            else -> {}
        }
    }
}

private fun DSLContext.renameAlbumsOf(artist: MetadataRecord) {
    val albums = fetch(METADATA, METADATA.PARENT_ID.eq(artist.id), METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ALBUM))
    albums.filter { it.originalTitle != artist.title }.forEach { album ->
        renameArtist(album.id, artist.title)
        album.originalTitle = artist.title
        album.update()
    }
}

/** Tracks whose files name somebody else than the artist of their album keep them. */
private fun DSLContext.renameArtist(
    albumId: MetadataId,
    name: String?,
) {
    val ownArtist = findOwnArtistId(albumId)?.let(::findKey)?.substringAfter('/')?.substringAfter('/') ?: return
    fetch(METADATA, METADATA.PARENT_ID.eq(albumId), METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_TRACK)).forEach { track ->
        val tags = select(MUSIC_FILE.TAGS)
            .from(MUSIC_FILE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MUSIC_FILE.MEDIA_LINK_ID))
            .where(MEDIA_LINK.METADATA_ID.eq(track.id))
            .fetch(MUSIC_FILE.TAGS)
            .filterNotNull()
        if (tags.none { normalizeName(it.toMusicTags().artist) == ownArtist }) return@forEach
        withoutLocked(track.id, mapOf(MediaField.ARTIST to name)).values.forEach { artist ->
            track.originalTitle = artist
            track.update()
        }
    }
}

/** The key of an album keeps the artist that its files name, so that new files still find it. */
private fun DSLContext.moveAlbum(
    album: MetadataRecord,
    artistName: String,
) {
    val oldArtistId = album.parentId
    val ownArtistId = findOwnArtistId(album.id) ?: return
    val artist = findArtist(ownArtistId, artistName) ?: createArtist(ownArtistId, artistName) ?: return
    album.parentId = artist.first
    album.originalTitle = artist.second
    // Whether the old one is still used depends on it.
    update(METADATA).set(METADATA.PARENT_ID, artist.first).where(METADATA.ID.eq(album.id)).execute()
    if (oldArtistId != null && oldArtistId != artist.first) deleteUnusedArtist(oldArtistId)
}

private fun DSLContext.findKey(id: MetadataId): String? =
    select(MUSIC_TITLE.KEY)
        .from(MUSIC_TITLE)
        .where(MUSIC_TITLE.METADATA_ID.eq(id))
        .fetchOne(MUSIC_TITLE.KEY)

/** The artist of the album by its files. */
internal fun DSLContext.findOwnArtistId(albumId: MetadataId): MetadataId? =
    findKey(albumId)
        ?.split('/', limit = 3)
        ?.getOrNull(1)
        ?.let(::MetadataId)

/** The album is by [artistId] for its files from now on. False when that artist already has the same one. */
internal fun DSLContext.changeOwnArtist(
    albumId: MetadataId,
    artistId: MetadataId,
): Boolean {
    val (type, oldArtistId, release) = findKey(albumId)?.split('/', limit = 3) ?: return false
    val key = "$type/$artistId/$release"
    if (fetchExists(MUSIC_TITLE, MUSIC_TITLE.KEY.eq(key))) return false
    update(MUSIC_TITLE).set(MUSIC_TITLE.KEY, key).where(MUSIC_TITLE.METADATA_ID.eq(albumId)).execute()
    deleteUnusedArtist(MetadataId(oldArtistId))
    return true
}

/** Like `artist/<library>/`. */
private fun DSLContext.findArtistKeyPrefix(artistId: MetadataId): String? =
    findKey(artistId)
        ?.split('/', limit = 3)
        ?.take(2)
        ?.joinToString("/", postfix = "/")

/** One in the library of [siblingId] that is shown as [name], or that the files call so. The sibling itself comes first. */
private fun DSLContext.findArtist(
    siblingId: MetadataId,
    name: String,
): Pair<MetadataId, String>? {
    val prefix = findArtistKeyPrefix(siblingId) ?: return null
    val artists = select(METADATA.ID, METADATA.TITLE, MUSIC_TITLE.KEY)
        .from(METADATA)
        .join(MUSIC_TITLE)
        .on(MUSIC_TITLE.METADATA_ID.eq(METADATA.ID))
        .where(MUSIC_TITLE.KEY.startsWith(prefix))
        .fetch()
    val wanted = normalizeName(name)
    val match = artists.sortedBy { it.value1() != siblingId }.firstOrNull { normalizeName(it.value2().orEmpty()) == wanted }
        ?: artists.firstOrNull { it.value3() == "$prefix$wanted" }
    return match?.let { it.value1()!! to it.value2().orEmpty() }
}

private fun DSLContext.createArtist(
    siblingId: MetadataId,
    name: String,
): Pair<MetadataId, String>? {
    val prefix = findArtistKeyPrefix(siblingId) ?: return null
    val now = Clock.System.now()
    val id = MetadataId(ObjectId.next())
    val artist = Metadata(
        id = id,
        title = name,
        createdAt = now,
        updatedAt = now,
        mediaKind = MediaKind.MUSIC,
        mediaType = MediaType.MUSIC_ARTIST,
    )
    insertInto(METADATA).set(MetadataRecord(artist)).execute()
    insertInto(MUSIC_TITLE).set(MUSIC_TITLE.METADATA_ID, id).set(MUSIC_TITLE.KEY, "$prefix${normalizeName(name)}").execute()
    return id to name
}

/** Deletes an artist without albums, unless one that was moved to another artist still has it in its key. */
internal fun DSLContext.deleteUnusedArtist(artistId: MetadataId) {
    if (fetchExists(METADATA, METADATA.PARENT_ID.eq(artistId))) return
    if (fetchExists(MUSIC_TITLE, MUSIC_TITLE.KEY.startsWith("album/${artistId.value}/"))) return
    deleteFrom(METADATA).where(METADATA.ID.eq(artistId), METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ARTIST)).execute()
}

/** The fields of a title that a user has entered. */
internal fun DSLContext.findLockedFields(id: MetadataId): Set<MediaField> {
    val names = select(METADATA_FIELD_SOURCE.FIELD_NAME)
        .from(METADATA_FIELD_SOURCE)
        .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(id), METADATA_FIELD_SOURCE.LOCKED.isTrue)
        .fetch(METADATA_FIELD_SOURCE.FIELD_NAME)
        .toSet()
    return MediaField.entries.filter { it.name.lowercase() in names }.toSet()
}

/** Remembers those of the [values] that a user has replaced, for when the edit is undone, and returns the others. */
internal fun DSLContext.withoutLocked(
    id: MetadataId,
    values: Map<MediaField, String?>,
): Map<MediaField, String?> {
    val locked = findLockedFields(id)
    values.filterKeys(locked::contains).forEach { (field, value) ->
        update(METADATA_FIELD_SOURCE)
            .set(METADATA_FIELD_SOURCE.PROVIDER_VALUE, value)
            .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(id), METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.name.lowercase()))
            .execute()
    }
    return values - locked
}

/** What a field would have without the edit of a user. */
internal fun DSLContext.findProviderValue(
    id: MetadataId,
    field: MediaField,
): String? =
    select(METADATA_FIELD_SOURCE.PROVIDER_VALUE)
        .from(METADATA_FIELD_SOURCE)
        .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(id), METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.name.lowercase()))
        .fetchOne(METADATA_FIELD_SOURCE.PROVIDER_VALUE)
