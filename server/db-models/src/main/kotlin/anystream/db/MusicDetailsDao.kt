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
import anystream.db.tables.references.MUSIC_DETAILS
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.MediaField
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.impl.DSL
import kotlin.time.Clock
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
    /** Whether a user has chosen it. */
    val isChosen: Boolean = false,
    /** The names of an album that a user has chosen. */
    val title: String? = null,
    val artist: String? = null,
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
                    isChosen = row.isChosen == true,
                    title = row.title,
                    artist = row.artist,
                )
            }

    suspend fun findTitle(id: MetadataId): Metadata? =
        db
            .selectFrom(METADATA)
            .where(METADATA.ID.eq(id))
            .awaitInto<Metadata>()
            .singleOrNull()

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
            MUSIC_DETAILS.IS_CHOSEN to details.isChosen,
            MUSIC_DETAILS.TITLE to details.title,
            MUSIC_DETAILS.ARTIST to details.artist,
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

    /**
     * Puts what was found into the gaps that the [tags] of the files leave. What a user has chosen comes before the tags.
     * Has to be guarded by the caller.
     *
     * @param replaces whether everything can be that of another album before.
     */
    suspend fun fillAlbum(
        albumId: MetadataId,
        tags: List<MusicTags>,
        replaces: Boolean = false,
    ) {
        val details = find(albumId)
        val chosen = details?.takeIf(MusicDetails::isChosen)
        val ownGenres = tags.flatMap(MusicTags::genres).distinctBy(String::lowercase)
        val ownYear = tags.firstNotNullOfOrNull(MusicTags::year)
        val foundGenres = details?.genres.orEmpty()
        val genres = if (chosen == null) ownGenres.ifEmpty { foundGenres } else foundGenres.ifEmpty { ownGenres }
        val year = if (chosen == null) ownYear ?: details?.year else chosen.year ?: ownYear
        update(albumId) { tx ->
            val artist = chosen?.artist ?: tx.findOwnArtistId(albumId)?.let { id -> tx.fetchOne(METADATA, METADATA.ID.eq(id))?.title }
            buildMap {
                put(MediaField.GENRES, genres.toStoredNames())
                if (replaces || details?.description != null) put(MediaField.OVERVIEW, details?.description)
                if (replaces || chosen != null || (ownYear == null && year != null)) put(MediaField.YEAR, year?.toString())
                if (replaces || chosen != null) {
                    (chosen?.title ?: tags.firstOrNull()?.album)?.let { put(MediaField.TITLE, it) }
                    artist?.let { put(MediaField.ARTIST, it) }
                }
            }
        }
    }

    /** Files never have a text about an artist. */
    suspend fun fillArtist(
        artistId: MetadataId,
        details: MusicDetails,
        replaces: Boolean = false,
    ) {
        if (replaces || details.description != null) update(artistId) { mapOf(MediaField.OVERVIEW to details.description) }
    }

    private suspend fun update(
        id: MetadataId,
        findValues: (DSLContext) -> Map<MediaField, String?>,
    ) = withContext(Dispatchers.IO) {
        db.transaction { configuration ->
            val tx = DSL.using(configuration)
            val row = tx.fetchOne(METADATA, METADATA.ID.eq(id)) ?: return@transaction
            val before = row.intoMap()
            val values = tx.withoutLocked(id, findValues(tx))
            if (MediaField.OVERVIEW in values) row.overview = values[MediaField.OVERVIEW]
            tx.storeMusicFields(row, values)
            if (row.intoMap() != before) {
                row.updatedAt = Clock.System.now()
                row.update()
            }
        }
    }

    /** @param isRequested whether a user still waits for an answer. */
    suspend fun setNextLookup(
        id: MetadataId,
        time: Instant,
        isRequested: Boolean = false,
    ) = db.setNextLookup(id, time, isRequested)

    suspend fun isLookupRequested(id: MetadataId): Boolean = db.isLookupRequested(id)
}

/** Whether a user has chosen what the title is. */
internal fun DSLContext.isMatchChosen(id: MetadataId): Boolean =
    fetchExists(MUSIC_DETAILS, MUSIC_DETAILS.METADATA_ID.eq(id), MUSIC_DETAILS.IS_CHOSEN.isTrue)
