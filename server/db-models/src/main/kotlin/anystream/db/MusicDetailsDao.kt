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

import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.MUSIC_DETAILS
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.api.MediaField
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.json.Json
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.selectOne
import kotlin.time.Instant

/** Whether the server may ask others about music. */
const val LOOK_UP_MUSIC_SETTING = "music.look_up_details"

/** What was found about an album or artist. */
data class MusicDetails(
    /** What was looked for. */
    val lookedUp: String,
    /** At MusicBrainz, null when nothing was found. */
    val foundId: String? = null,
    /** Of an album with only one artist. */
    val artistId: String? = null,
    val description: String? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    /** Has to be shown with the picture. */
    val pictureCredit: String? = null,
)

/** What the internet tells about music, apart from what is read from the files. */
@SingleIn(ServerScope::class)
@Inject
class MusicDetailsDao(
    private val db: DSLContext,
) {
    suspend fun find(id: MetadataId): MusicDetails? =
        db
            .selectFrom(MUSIC_DETAILS)
            .where(MUSIC_DETAILS.METADATA_ID.eq(id))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.let { row ->
                MusicDetails(
                    lookedUp = row.lookedUp,
                    foundId = row.musicbrainzId,
                    artistId = row.artistId,
                    description = row.description,
                    year = row.year,
                    genres = Json.decodeFromString(row.genres),
                    pictureCredit = row.pictureCredit,
                )
            }

    suspend fun save(
        id: MetadataId,
        details: MusicDetails,
    ) {
        val values = mapOf(
            MUSIC_DETAILS.LOOKED_UP to details.lookedUp,
            MUSIC_DETAILS.MUSICBRAINZ_ID to details.foundId,
            MUSIC_DETAILS.ARTIST_ID to details.artistId,
            MUSIC_DETAILS.DESCRIPTION to details.description,
            MUSIC_DETAILS.YEAR to details.year,
            MUSIC_DETAILS.GENRES to Json.encodeToString(details.genres),
            MUSIC_DETAILS.PICTURE_CREDIT to details.pictureCredit,
        )
        db
            .insertInto(MUSIC_DETAILS)
            .set(MUSIC_DETAILS.METADATA_ID, id)
            .set(values)
            .onConflict(MUSIC_DETAILS.METADATA_ID)
            .doUpdate()
            .set(values)
            .awaitFirstOrNull()
    }

    /** The id at MusicBrainz that most of the albums of an artist name. */
    suspend fun findArtistId(artistId: MetadataId): String? =
        db
            .select(MUSIC_DETAILS.ARTIST_ID)
            .from(MUSIC_DETAILS)
            .join(METADATA)
            .on(METADATA.ID.eq(MUSIC_DETAILS.METADATA_ID))
            .where(METADATA.PARENT_ID.eq(artistId), MUSIC_DETAILS.ARTIST_ID.isNotNull)
            .awaitInto<String>()
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key

    /** Puts what was found into the gaps that the [tags] of the files leave. Has to be guarded by the caller. */
    suspend fun fillAlbum(
        albumId: MetadataId,
        tags: List<MusicTags>,
    ) {
        val details = find(albumId)
        val genres = tags.flatMap(MusicTags::genres).ifEmpty { details?.genres.orEmpty() }
        MusicFileDao(db).setGenres(albumId, genres)
        if (details == null) return
        fillDescription(albumId, details)
        val year = details.year?.takeIf { tags.all { it.year == null } } ?: return
        db
            .update(METADATA)
            .set(METADATA.FIRST_AVAILABLE_AT, LocalDate(year, 1, 1).atStartOfDayIn(TimeZone.UTC))
            .where(METADATA.ID.eq(albumId), isNotLocked(MediaField.RELEASE_DATE))
            .awaitFirstOrNull()
    }

    /** Files never have a text about an artist or album. */
    suspend fun fillDescription(
        id: MetadataId,
        details: MusicDetails,
    ) {
        if (details.description == null) return
        db
            .update(METADATA)
            .set(METADATA.OVERVIEW, details.description)
            .where(METADATA.ID.eq(id), isNotLocked(MediaField.OVERVIEW))
            .awaitFirstOrNull()
    }

    suspend fun setNextLookup(
        id: MetadataId,
        time: Instant,
    ) = db.setNextLookup(id, time)
}

private fun isNotLocked(field: MediaField): Condition =
    notExists(
        selectOne()
            .from(METADATA_FIELD_SOURCE)
            .where(
                METADATA_FIELD_SOURCE.METADATA_ID.eq(METADATA.ID),
                METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.name.lowercase()),
                METADATA_FIELD_SOURCE.LOCKED.isTrue,
            ),
    )
