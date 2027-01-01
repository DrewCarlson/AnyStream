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
package anystream.metadata.core

import anystream.db.replaceReleaseDates
import anystream.db.replaceTitleSearch
import anystream.db.tables.records.MetadataCompanyRecord
import anystream.db.tables.records.MetadataCountryRecord
import anystream.db.tables.records.MetadataGenreRecord
import anystream.db.tables.records.MetadataNetworkRecord
import anystream.db.tables.records.MetadataRatingRecord
import anystream.db.tables.records.MetadataRecommendationRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.tables.references.METADATA_COMPANY
import anystream.db.tables.references.METADATA_COUNTRY
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.METADATA_KEYWORD
import anystream.db.tables.references.METADATA_NETWORK
import anystream.db.tables.references.METADATA_RATING
import anystream.db.tables.references.METADATA_RECOMMENDATION
import anystream.db.tables.references.TAG
import anystream.db.transactionCoroutine
import anystream.metadata.core.api.ProviderAlias
import anystream.metadata.core.api.ProviderCollection
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.nfo.NfoTitle
import anystream.metadata.nfo.withNamesFirst
import anystream.models.CollectionId
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.RemoteId
import anystream.models.TagId
import anystream.models.TagType
import anystream.models.TitleAliasRow
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.TvNetwork
import anystream.models.api.MediaField
import anystream.util.ObjectId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import kotlin.math.round
import kotlin.time.Instant

private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")
private val RATING_SOURCE = Regex("[a-z0-9]{1,32}")
private val TEN_POINT_SOURCES = setOf("tmdb", "imdb", "tvdb", "trakt")

/** The names that clients know, however a provider spells them. */
private val KNOWN_SOURCES = TEN_POINT_SOURCES + setOf("rottentomatoes", "metacritic")

internal val ProviderRecord.Movie.validTrailerId: String? get() = trailerId?.takeIf(YOUTUBE_ID::matches)
internal val ProviderRecord.TvShow.validTrailerId: String? get() = trailerId?.takeIf(YOUTUBE_ID::matches)

/** Null when it can't be a rating, like the 0 of a title nobody rated yet. */
private fun ProviderRating.validOrNull(): ProviderRating? {
    val name = source.lowercase()
    val source = name.filter(Char::isLetterOrDigit).takeIf(KNOWN_SOURCES::contains) ?: name
    val rounded = if (value.isFinite()) round(value * 10) / 10 else return null
    val highest = if (source in TEN_POINT_SOURCES) 10.0 else 100.0
    if (!RATING_SOURCE.matches(source) || rounded <= 0 || rounded > highest) return null
    return ProviderRating(source, rounded, votes?.takeIf { it > 0 })
}

/** Without those that are stored as the title already. */
private fun List<ProviderAlias>.toRows(
    metadataId: MetadataId,
    title: String,
    originalTitle: String?,
): List<TitleAliasRow> =
    map { TitleAliasRow(metadataId, it.title.trim(), it.language?.ifBlank { null }) }
        .filter { it.title.isNotEmpty() && it.title != title && it.title != originalTitle }

/** The last day of its year when that is all that is known, as the movie surely exists by then. */
internal fun ProviderRecord.Movie.toDateRows(metadataId: MetadataId): List<TitleReleaseDateRow> =
    releaseDates
        .map { TitleReleaseDateRow(metadataId, it.type, it.country?.uppercase().orEmpty(), it.date) }
        .ifEmpty {
            val date = releaseDate?.toLocalDateTime(TimeZone.UTC)?.date ?: year?.let { LocalDate(it, 12, 31) }
            listOfNotNull(date?.let { TitleReleaseDateRow(metadataId, ReleaseDateType.OTHER, "", it) })
        }

/** Writes what the details of a movie or show contain next to its main fields and credits. */
internal class MetadataExtrasWriter(
    private val db: DSLContext,
    private val mutex: Mutex,
) {
    suspend fun replace(
        metadataId: MetadataId,
        record: ProviderRecord.Movie,
        dates: List<TitleReleaseDateRow>,
        locked: Set<MediaField>,
        now: Instant,
    ) {
        val originalTitle = record.originalTitle?.ifBlank { null }
        val sortTitle = record.sortTitle?.ifBlank { null }
        val tagline = record.tagline?.ifBlank { null }
        db.updateProviderValues(
            metadataId,
            locked,
            mapOf(MediaField.ORIGINAL_TITLE to originalTitle, MediaField.SORT_TITLE to sortTitle, MediaField.TAGLINE to tagline),
        )
        transaction { tx ->
            tx
                .update(METADATA)
                .set(METADATA.TRAILER_ID, record.validTrailerId)
                .set(
                    buildMap<Field<*>, Any?> {
                        if (MediaField.ORIGINAL_TITLE !in locked) this[METADATA.ORIGINAL_TITLE] = originalTitle
                        if (MediaField.SORT_TITLE !in locked) this[METADATA.SORT_TITLE] = sortTitle
                        if (MediaField.TAGLINE !in locked) this[METADATA.TAGLINE] = tagline
                    },
                ).where(METADATA.ID.eq(metadataId))
                .execute()
            tx.replaceGenres(metadataId, record.genres)
            tx.replaceKeywords(metadataId, record.keywords)
            record.countries?.let { tx.replaceCountries(metadataId, it) }
            tx.replaceCompanies(metadataId, record.companies)
            tx.replaceRatings(metadataId, record.ratings)
            tx.replaceRecommendations(metadataId, record.recommendations)
            tx.replaceCollection(record.remoteId, record.collection)
            tx.replaceReleaseDates(metadataId, dates)
            val info = TitleSearchInfoRow(
                metadataId = metadataId,
                imdbId = record.imdbId,
                originalLanguage = record.originalLanguage,
                datesLoadedAt = now,
                providerIsAnime = record.isAnime,
            )
            tx.replaceTitleSearch(info, record.aliases.toRows(metadataId, record.title, record.originalTitle))
        }
    }

    suspend fun replace(
        metadataId: MetadataId,
        record: ProviderRecord.TvShow,
        locked: Set<MediaField>,
    ) {
        val originalTitle = record.originalTitle?.ifBlank { null }
        val sortTitle = record.sortTitle?.ifBlank { null }
        db.updateProviderValues(
            metadataId,
            locked,
            mapOf(MediaField.ORIGINAL_TITLE to originalTitle, MediaField.SORT_TITLE to sortTitle),
        )
        transaction { tx ->
            tx
                .update(METADATA)
                .set(METADATA.TRAILER_ID, record.validTrailerId)
                .set(METADATA.SHOW_STATUS, parseShowStatus(record.status))
                .set(
                    buildMap<Field<*>, Any?> {
                        if (MediaField.ORIGINAL_TITLE !in locked) this[METADATA.ORIGINAL_TITLE] = originalTitle
                        if (MediaField.SORT_TITLE !in locked) this[METADATA.SORT_TITLE] = sortTitle
                    },
                ).where(METADATA.ID.eq(metadataId))
                .execute()
            tx.replaceGenres(metadataId, record.genres)
            tx.replaceKeywords(metadataId, record.keywords)
            record.countries?.let { tx.replaceCountries(metadataId, it) }
            tx.replaceNetworks(metadataId, record.networks)
            tx.replaceRatings(metadataId, record.ratings)
            tx.replaceRecommendations(metadataId, record.recommendations)
            val info = TitleSearchInfoRow(
                metadataId = metadataId,
                imdbId = record.imdbId,
                tvdbId = record.tvdbId,
                originalLanguage = record.originalLanguage,
                providerIsAnime = record.isAnime,
            )
            tx.replaceTitleSearch(info, record.aliases.toRows(metadataId, record.title, record.originalTitle))
        }
    }

    /** Replaces only what [nfo] mentions of a movie or show. */
    suspend fun apply(
        metadataId: MetadataId,
        nfo: NfoTitle,
        isMovie: Boolean,
    ) = transaction { tx ->
        if (nfo.genres.isNotEmpty()) tx.replaceGenres(metadataId, nfo.genres)
        if (nfo.companies.isNotEmpty() && isMovie) tx.replaceCompanies(metadataId, nfo.companies)
        if (nfo.companies.isNotEmpty() && !isMovie) {
            tx.replaceNetworks(metadataId, tx.findNetworks(metadataId).withNamesFirst(nfo.companies))
        }
        if (nfo.ratings.isNotEmpty()) tx.replaceRatings(metadataId, nfo.ratings + tx.findRatings(metadataId))
    }

    private suspend fun transaction(block: (DSLContext) -> Unit) =
        mutex.withLock {
            db.transactionCoroutine { configuration -> block(DSL.using(configuration)) }
        }

    private fun DSLContext.replaceGenres(
        metadataId: MetadataId,
        names: List<String>,
    ) {
        deleteFrom(METADATA_GENRE).where(METADATA_GENRE.METADATA_ID.eq(metadataId)).execute()
        batchInsert(tagIds(names, TagType.GENRE).map { MetadataGenreRecord(metadataId, it) }).execute()
    }

    private fun DSLContext.replaceKeywords(
        metadataId: MetadataId,
        keywords: List<String>,
    ) {
        deleteFrom(METADATA_KEYWORD).where(METADATA_KEYWORD.METADATA_ID.eq(metadataId)).execute()
        val names = keywords.map { it.trim().lowercase() }.filter { it.length in 1..120 }.distinct()
        if (names.isEmpty()) return
        val insert = insertInto(METADATA_KEYWORD, METADATA_KEYWORD.METADATA_ID, METADATA_KEYWORD.NAME)
        names.fold(insert) { statement, name -> statement.values(metadataId, name) }.execute()
    }

    private fun DSLContext.replaceCountries(
        metadataId: MetadataId,
        countries: List<String>,
    ) {
        deleteFrom(METADATA_COUNTRY).where(METADATA_COUNTRY.METADATA_ID.eq(metadataId)).execute()
        val codes = countries.map { it.trim().uppercase() }.filter { it.length == 2 }.distinct()
        batchInsert(codes.map { MetadataCountryRecord(metadataId, it) }).execute()
    }

    private fun DSLContext.findNetworks(metadataId: MetadataId): List<TvNetwork> =
        selectFrom(METADATA_NETWORK)
            .where(METADATA_NETWORK.METADATA_ID.eq(metadataId))
            .orderBy(METADATA_NETWORK.POSITION)
            .fetch()
            .map { TvNetwork(it.name, it.tmdbId, it.originCountry) }

    private fun DSLContext.replaceNetworks(
        metadataId: MetadataId,
        networks: List<TvNetwork>,
    ) {
        val rows = networks
            .filter { it.name.isNotBlank() }
            .distinct()
            .mapIndexed { position, network ->
                MetadataNetworkRecord(metadataId, position, network.name, network.tmdbId, network.originCountry)
            }
        deleteFrom(METADATA_NETWORK).where(METADATA_NETWORK.METADATA_ID.eq(metadataId)).execute()
        batchInsert(rows).execute()
        update(METADATA)
            .set(METADATA.NETWORK, rows.firstOrNull()?.name)
            .where(METADATA.ID.eq(metadataId))
            .execute()
    }

    private fun DSLContext.replaceCompanies(
        metadataId: MetadataId,
        names: List<String>,
    ) {
        deleteFrom(METADATA_COMPANY).where(METADATA_COMPANY.METADATA_ID.eq(metadataId)).execute()
        batchInsert(tagIds(names, TagType.COMPANY).map { MetadataCompanyRecord(metadataId, it) }).execute()
    }

    private fun DSLContext.tagIds(
        names: List<String>,
        type: TagType,
    ): List<TagId> =
        names
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinctBy(String::lowercase)
            .map { name ->
                select(TAG.ID)
                    .from(TAG)
                    .where(TAG.TYPE.eq(type))
                    .and(TAG.NAME.equalIgnoreCase(name))
                    .fetchAny()
                    ?.value1()
                    ?: TagId(ObjectId.next()).also { id ->
                        insertInto(TAG)
                            .set(TAG.ID, id)
                            .set(TAG.NAME, name)
                            .set(TAG.TYPE, type)
                            .execute()
                    }
            }.distinct()

    private fun DSLContext.replaceRatings(
        metadataId: MetadataId,
        ratings: List<ProviderRating>,
    ) {
        deleteFrom(METADATA_RATING).where(METADATA_RATING.METADATA_ID.eq(metadataId)).execute()
        val rows = ratings
            .mapNotNull(ProviderRating::validOrNull)
            .distinctBy(ProviderRating::source)
            .map { MetadataRatingRecord(metadataId, it.source, it.value, it.votes) }
        batchInsert(rows).execute()
    }

    private fun DSLContext.findRatings(metadataId: MetadataId): List<ProviderRating> =
        fetch(METADATA_RATING, METADATA_RATING.METADATA_ID.eq(metadataId)).map { ProviderRating(it.source, it.value, it.votes) }

    private fun DSLContext.replaceRecommendations(
        metadataId: MetadataId,
        remoteIds: List<RemoteId>,
    ) {
        deleteFrom(METADATA_RECOMMENDATION).where(METADATA_RECOMMENDATION.METADATA_ID.eq(metadataId)).execute()
        val rows = remoteIds.distinct().mapIndexed { index, remoteId ->
            MetadataRecommendationRecord(metadataId, remoteId.canonical, index)
        }
        batchInsert(rows).execute()
    }

    private fun DSLContext.replaceCollection(
        movie: RemoteId,
        collection: ProviderCollection?,
    ) {
        deleteFrom(METADATA_COLLECTION_ITEM).where(METADATA_COLLECTION_ITEM.REMOTE_ID.eq(movie.canonical)).execute()
        if (collection == null || collection.name.isBlank()) return
        insertInto(METADATA_COLLECTION)
            .set(METADATA_COLLECTION.ID, CollectionId(ObjectId.next()))
            .set(METADATA_COLLECTION.REMOTE_ID, collection.remoteId)
            .set(METADATA_COLLECTION.NAME, collection.name)
            .onConflict(METADATA_COLLECTION.REMOTE_ID)
            .doUpdate()
            .set(METADATA_COLLECTION.NAME, collection.name)
            .execute()
        val id = select(METADATA_COLLECTION.ID)
            .from(METADATA_COLLECTION)
            .where(METADATA_COLLECTION.REMOTE_ID.eq(collection.remoteId))
            .fetchSingle()
            .value1()
        for (remoteId in (collection.movies + movie).distinct()) {
            insertInto(METADATA_COLLECTION_ITEM)
                .set(METADATA_COLLECTION_ITEM.COLLECTION_ID, id)
                .set(METADATA_COLLECTION_ITEM.REMOTE_ID, remoteId.canonical)
                .onConflictDoNothing()
                .execute()
        }
    }
}
