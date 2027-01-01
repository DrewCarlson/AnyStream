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
package anystream.metadata.nfo

import anystream.db.findDefaultNumber
import anystream.db.tables.records.MetadataNfoRecord
import anystream.db.tables.references.LIBRARY_NFO
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COMPANY
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.METADATA_NETWORK
import anystream.db.tables.references.METADATA_NFO
import anystream.db.tables.references.METADATA_RATING
import anystream.db.tables.references.SHOW_ORDER
import anystream.db.tables.references.TAG
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.transactionCoroutine
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.isWithinPath
import anystream.di.ServerScope
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.findLockId
import anystream.metadata.core.findLockedFields
import anystream.metadata.core.store
import anystream.metadata.core.updateProviderValues
import anystream.models.CreditType
import anystream.models.LibraryId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.MediaField
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Table
import org.jooq.impl.DSL
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

private val json = Json { ignoreUnknownKeys = true }

/** What the NFO file at [filePath] says about the title [metadataId]. */
data class StoredNfo(
    val metadataId: MetadataId,
    val filePath: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val title: NfoTitle,
)

enum class NfoChange {
    NONE,
    APPLIED,

    /** Only the provider knows what stood there without the file. */
    NEEDS_REFRESH,
}

/** Keeps what NFO files say about titles. It comes before what a provider says, but behind what a user entered. */
@SingleIn(ServerScope::class)
@Inject
class NfoMetadata(
    private val db: DSLContext,
    private val writer: MetadataWriter,
) {
    suspend fun findAll(ids: Collection<MetadataId>): Map<MetadataId, StoredNfo> =
        withContext(Dispatchers.IO) {
            ids
                .distinct()
                .chunked(MAX_IDS)
                .flatMap { db.fetch(METADATA_NFO, METADATA_NFO.METADATA_ID.`in`(it)) }
                .associate { it.metadataId to it.toStored() }
        }

    /** Those of files at or below [path]. */
    suspend fun findBelow(path: String): List<StoredNfo> =
        withContext(Dispatchers.IO) {
            db.fetch(METADATA_NFO, METADATA_NFO.FILE_PATH.isWithinPath(path)).toList().map { it.toStored() }
        }

    suspend fun save(
        title: Metadata,
        nfo: StoredNfo,
    ): NfoChange =
        writer.titleLocks.withLock(db.findLockId(title)) {
            val old = findAll(listOf(title.id))[title.id]?.title ?: NfoTitle()
            val content = json.encodeToString(NfoTitle.serializer(), nfo.title)
            db
                .insertInto(METADATA_NFO)
                .set(MetadataNfoRecord(title.id, nfo.filePath, nfo.sizeBytes, nfo.modifiedAt, content))
                .onConflict(METADATA_NFO.METADATA_ID)
                .doUpdate()
                .set(METADATA_NFO.FILE_PATH, nfo.filePath)
                .set(METADATA_NFO.SIZE_BYTES, nfo.sizeBytes)
                .set(METADATA_NFO.MODIFIED_AT, nfo.modifiedAt)
                .set(METADATA_NFO.CONTENT, content)
                .awaitFirstOrNull()
            when {
                old == nfo.title -> {
                    NfoChange.NONE
                }

                !nfo.title.covers(old) && title.remoteId != null -> {
                    NfoChange.NEEDS_REFRESH
                }

                else -> {
                    apply(title, nfo.title)
                    NfoChange.APPLIED
                }
            }
        }

    /** The title keeps what the file said until it is refreshed. */
    suspend fun remove(id: MetadataId) {
        db
            .deleteFrom(METADATA_NFO)
            .where(METADATA_NFO.METADATA_ID.eq(id))
            .awaitFirstOrNull()
    }

    private suspend fun apply(
        title: Metadata,
        nfo: NfoTitle,
    ) {
        val editable = MediaField.of(title.mediaType)
        val values = nfo.fields.filterKeys { it in editable }
        val locked = db.findLockedFields(title.id)[title.id].orEmpty()
        db.updateProviderValues(title.id, locked, values)
        val isMovie = title.mediaType == MediaType.MOVIE
        val isRoot = isMovie || title.mediaType == MediaType.TV_SHOW
        db.transactionCoroutine { configuration ->
            val row = configuration.dsl().fetchOne(METADATA, METADATA.ID.eq(title.id)) ?: return@transactionCoroutine
            values.filterKeys { it !in locked }.forEach { (field, value) -> row.store(field, value) }
            if (title.mediaType != MediaType.TV_SEASON) {
                if (title.mediaType != MediaType.TV_SHOW) nfo.runtimeMinutes?.let { row.runtime = it.minutes }
                nfo.tmdbPercent?.let { row.tmdbRating = it }
            }
            if (isRoot) nfo.trailerId?.let { row.trailerId = it }
            row.updatedAt = Clock.System.now()
            row.update()
        }
        if (isRoot) writer.extrasWriter.apply(title.id, nfo, isMovie)
        if (nfo.credits.isNotEmpty() && title.mediaType != MediaType.TV_SEASON) {
            writer.creditsWriter.replace(title.id, findCredits(title.id).withNfo(nfo.credits))
        }
    }

    /** Everything that an NFO file can say about the title [id], as it is shown. */
    suspend fun describe(id: MetadataId): NfoEntry? =
        withContext(Dispatchers.IO) {
            val row = db.fetchOne(METADATA, METADATA.ID.eq(id)) ?: return@withContext null
            val kind = when (row.mediaType) {
                MediaType.MOVIE -> NfoKind.MOVIE

                MediaType.TV_SHOW -> NfoKind.SHOW

                MediaType.TV_SEASON -> NfoKind.SEASON

                MediaType.TV_EPISODE -> NfoKind.EPISODE

                MediaType.MUSIC_ARTIST,
                MediaType.MUSIC_ALBUM,
                MediaType.MUSIC_TRACK,
                MediaType.AUDIOBOOK,
                MediaType.BOOK,
                -> return@withContext null
            }
            val percent = row.tmdbRating?.takeIf { it > 0 }
            val ratings = db
                .fetch(METADATA_RATING, METADATA_RATING.METADATA_ID.eq(id))
                .toList()
                .map { ProviderRating(it.source, it.value, it.votes) }
                .ifEmpty { listOfNotNull(percent?.let { ProviderRating("tmdb", it / 10.0) }) }
            val number = if (kind == NfoKind.EPISODE) {
                val order = db.fetchOne(SHOW_ORDER, SHOW_ORDER.METADATA_ID.eq(row.rootId))?.appliedOrder
                findDefaultNumber(row.remoteId, row.parentIndex, row.index, order)
            } else {
                null
            }
            val searchInfo = db
                .select(TITLE_SEARCH_INFO.ORIGINAL_LANGUAGE, TITLE_SEARCH_INFO.TVDB_ID)
                .from(TITLE_SEARCH_INFO)
                .where(TITLE_SEARCH_INFO.METADATA_ID.eq(id))
                .fetchOne()
            NfoEntry(
                kind = kind,
                title = NfoTitle(
                    title = row.title,
                    originalTitle = row.originalTitle,
                    sortTitle = row.sortTitle,
                    tagline = row.tagline,
                    overview = row.overview,
                    releaseDate = row.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.date,
                    contentRating = row.contentRating,
                    contentRatingCountry = row.contentRatingCountry,
                    runtimeMinutes = row.runtime
                        ?.inWholeMinutes
                        ?.toInt()
                        ?.takeIf { it > 0 },
                    trailerId = row.trailerId,
                    genres = findTags(METADATA_GENRE, METADATA_GENRE.METADATA_ID, METADATA_GENRE.GENRE_ID, id),
                    companies = if (kind == NfoKind.SHOW) {
                        db
                            .select(METADATA_NETWORK.NAME)
                            .from(METADATA_NETWORK)
                            .where(METADATA_NETWORK.METADATA_ID.eq(id))
                            .orderBy(METADATA_NETWORK.POSITION)
                            .fetch { it.value1()!! }
                            .ifEmpty { listOfNotNull(row.network) }
                    } else {
                        findTags(METADATA_COMPANY, METADATA_COMPANY.METADATA_ID, METADATA_COMPANY.COMPANY_ID, id)
                    },
                    credits = findCredits(id).withoutDubs(searchInfo?.value1()),
                    ratings = ratings.sortedBy { it.source },
                ),
                ids = ExternalIds(tmdb = row.tmdbId, imdb = row.imdbId, tvdb = searchInfo?.value2()),
                seasonNumber = if (kind == NfoKind.SEASON) row.index else number?.season,
                episodeNumber = number?.episode,
            )
        }

    private fun findTags(
        table: Table<*>,
        metadataId: Field<MetadataId?>,
        tagId: Field<TagId?>,
        id: MetadataId,
    ): List<String> =
        db
            .select(TAG.NAME)
            .from(table)
            .join(TAG)
            .on(TAG.ID.eq(tagId))
            .where(metadataId.eq(id))
            .orderBy(TAG.NAME)
            .fetch()
            .toList()
            .mapNotNull { it.value1() }

    private suspend fun findCredits(id: MetadataId): List<ProviderCredit> =
        withContext(Dispatchers.IO) {
            db
                .select(
                    TAG.NAME,
                    TAG.TMDB_ID,
                    TAG.ANILIST_ID,
                    TAG.PROFILE_IMAGE_URL,
                    METADATA_CREDIT.TYPE,
                    METADATA_CREDIT.CHARACTER,
                    METADATA_CREDIT.JOB,
                    METADATA_CREDIT.ORDER,
                    METADATA_CREDIT.LANGUAGE,
                    METADATA_CREDIT.CHARACTER_IDS,
                ).from(METADATA_CREDIT)
                .join(TAG)
                .on(TAG.ID.eq(METADATA_CREDIT.PERSON_ID))
                .where(METADATA_CREDIT.METADATA_ID.eq(id))
                .orderBy(
                    METADATA_CREDIT.ORDER,
                    // The original voice of a character comes before the dubs.
                    DSL.`when`(METADATA_CREDIT.TYPE.eq(CreditType.CREW), TAG.NAME),
                    METADATA_CREDIT.rowid(),
                ).fetch()
                .toList()
                .map { row ->
                    ProviderCredit(
                        personName = row[TAG.NAME].orEmpty(),
                        personTmdbId = row[TAG.TMDB_ID],
                        type = if (row[METADATA_CREDIT.TYPE] == CreditType.CAST) ProviderCreditType.CAST else ProviderCreditType.CREW,
                        character = row[METADATA_CREDIT.CHARACTER],
                        job = row[METADATA_CREDIT.JOB]?.name,
                        order = row[METADATA_CREDIT.ORDER],
                        profileImageUrl = row[TAG.PROFILE_IMAGE_URL],
                        personAnilistId = row[TAG.ANILIST_ID],
                        language = row[METADATA_CREDIT.LANGUAGE],
                        characterIds = row[METADATA_CREDIT.CHARACTER_IDS].orEmpty().split(',').mapNotNull(String::toIntOrNull),
                    )
                }
        }

    /** Whether NFO files are written for the titles in a library. */
    suspend fun isWritten(libraryId: LibraryId): Boolean =
        withContext(Dispatchers.IO) { db.fetchExists(LIBRARY_NFO, LIBRARY_NFO.LIBRARY_ID.eq(libraryId)) }

    suspend fun setWritten(
        libraryId: LibraryId,
        isWritten: Boolean,
    ) {
        if (isWritten) {
            db
                .insertInto(LIBRARY_NFO)
                .set(LIBRARY_NFO.LIBRARY_ID, libraryId)
                .onConflictDoNothing()
                .awaitFirstOrNull()
        } else {
            db.deleteFrom(LIBRARY_NFO).where(LIBRARY_NFO.LIBRARY_ID.eq(libraryId)).awaitFirstOrNull()
        }
    }

    private companion object {
        /** How many titles are loaded with one query. */
        const val MAX_IDS = 500
    }
}

private fun MetadataNfoRecord.toStored() = StoredNfo(metadataId, filePath, sizeBytes, modifiedAt, content.toNfoTitle())

/** An unreadable one is empty. */
private fun String.toNfoTitle(): NfoTitle = runCatching { json.decodeFromString(NfoTitle.serializer(), this) }.getOrDefault(NfoTitle())

/** What NFO files say about the title [id] and its seasons or episodes. */
internal suspend fun DSLContext.findNfoTitles(id: MetadataId): Map<MetadataId, NfoTitle> =
    select(METADATA_NFO.METADATA_ID, METADATA_NFO.CONTENT)
        .from(METADATA_NFO)
        .where(
            METADATA_NFO.METADATA_ID.`in`(
                DSL.select(METADATA.ID).from(METADATA).where(METADATA.ID.eq(id).or(METADATA.PARENT_ID.eq(id))),
            ),
        ).fetchAsync()
        .await()
        .associate { checkNotNull(it.value1()) to it.value2().orEmpty().toNfoTitle() }
