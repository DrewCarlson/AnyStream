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
package anystream.data

import anystream.db.hasTitleFile
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.METADATA_NETWORK
import anystream.db.tables.references.METADATA_RATING
import anystream.db.tables.references.METADATA_RECOMMENDATION
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import anystream.db.util.awaitRows
import anystream.models.ContentAccess
import anystream.models.CreditJob
import anystream.models.MediaExtras
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.MovieCollection
import anystream.models.Rating
import anystream.models.RelatedTitles
import anystream.models.ShowStatus
import anystream.models.TvNetwork
import anystream.models.toMovieModel
import anystream.models.toTvShowModel
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.math.BigDecimal
import kotlin.time.Clock

private const val MAX_RELATED = 20
private const val LEAD_CAST = 8
private const val PERSON_SCORE = 2
private const val GENRE_SCORE = 1

/** One person, or two genres. */
private const val MIN_SIMILARITY = 2

/** The [MediaExtras] of movies and shows. Titles in them are only those with a file that the user can see. */
internal class MediaExtrasQueries(
    private val db: DSLContext,
) {
    suspend fun findExtras(
        metadata: Metadata,
        access: ContentAccess,
    ): MediaExtras {
        val collection = if (metadata.mediaType == MediaType.MOVIE) findCollection(metadata, access) else null
        return MediaExtras(
            originalTitle = metadata.originalTitle?.takeUnless { it.equals(metadata.title, ignoreCase = true) },
            ratings = findRatings(metadata.id),
            trailerId = metadata.trailerId,
            collection = collection,
            related = findRelated(metadata, collection?.movies.orEmpty().map { it.id }, access),
            showStatus = metadata.currentShowStatus(),
            network = metadata.network,
            networks = if (metadata.mediaType == MediaType.TV_SHOW) findNetworks(metadata.id) else emptyList(),
        )
    }

    /** An announced show has started once its first episode aired, also before its next refresh. */
    private fun Metadata.currentShowStatus(): ShowStatus? {
        val hasStarted = firstAvailableAt.let { it != null && it <= Clock.System.now() }
        return if (showStatus == ShowStatus.UPCOMING && hasStarted) ShowStatus.CONTINUING else showStatus
    }

    private suspend fun findNetworks(id: MetadataId): List<TvNetwork> =
        db
            .select(METADATA_NETWORK.NAME, METADATA_NETWORK.TMDB_ID, METADATA_NETWORK.ORIGIN_COUNTRY)
            .from(METADATA_NETWORK)
            .where(METADATA_NETWORK.METADATA_ID.eq(id))
            .orderBy(METADATA_NETWORK.POSITION)
            .awaitRows { rows -> rows.map { TvNetwork(it.value1()!!, it.value2(), it.value3()) } }

    private suspend fun findRatings(id: MetadataId): List<Rating> =
        db
            .select(METADATA_RATING.SOURCE, METADATA_RATING.VALUE, METADATA_RATING.VOTES)
            .from(METADATA_RATING)
            .where(METADATA_RATING.METADATA_ID.eq(id))
            .orderBy(METADATA_RATING.rowid())
            .awaitInto()

    private suspend fun findCollection(
        movie: Metadata,
        access: ContentAccess,
    ): MovieCollection? {
        val remoteId = movie.remoteId ?: return null
        val collection = db
            .select(METADATA_COLLECTION.ID, METADATA_COLLECTION.NAME)
            .from(METADATA_COLLECTION)
            .join(METADATA_COLLECTION_ITEM)
            .on(METADATA_COLLECTION_ITEM.COLLECTION_ID.eq(METADATA_COLLECTION.ID))
            .where(METADATA_COLLECTION_ITEM.REMOTE_ID.eq(remoteId))
            // The same one that its folder is named after.
            .orderBy(METADATA_COLLECTION.NAME)
            .limit(1)
            .awaitFirstOrNull() ?: return null
        val movies = db
            .select(METADATA)
            .from(METADATA_COLLECTION_ITEM)
            .join(METADATA)
            .on(METADATA.REMOTE_ID.eq(METADATA_COLLECTION_ITEM.REMOTE_ID))
            .where(METADATA_COLLECTION_ITEM.COLLECTION_ID.eq(collection.value1()))
            .and(METADATA.MEDIA_TYPE.eq(MediaType.MOVIE))
            .and(hasTitleFile(access))
            .orderBy(METADATA.FIRST_AVAILABLE_AT.asc().nullsLast())
            .awaitInto<Metadata>()
        return MovieCollection(
            id = checkNotNull(collection.value1()),
            name = checkNotNull(collection.value2()),
            movies = movies.map(Metadata::toMovieModel),
        )
    }

    /** [collectionIds] are left out because they are shown on their own. */
    private suspend fun findRelated(
        metadata: Metadata,
        collectionIds: List<MetadataId>,
        access: ContentAccess,
    ): RelatedTitles {
        val isCandidate = METADATA.MEDIA_TYPE
            .eq(metadata.mediaType)
            .and(METADATA.ID.notIn(collectionIds + metadata.id))
            .and(hasTitleFile(access))
        val related = findRecommended(metadata.id, isCandidate).ifEmpty { findSimilar(metadata.id, isCandidate, MAX_RELATED) }
        return when (metadata.mediaType) {
            MediaType.MOVIE -> RelatedTitles(movies = related.map(Metadata::toMovieModel))
            else -> RelatedTitles(tvShows = related.map(Metadata::toTvShowModel))
        }
    }

    private suspend fun findRecommended(
        id: MetadataId,
        isCandidate: Condition,
    ): List<Metadata> =
        db
            .select(METADATA)
            .from(METADATA_RECOMMENDATION)
            .join(METADATA)
            .on(METADATA.REMOTE_ID.eq(METADATA_RECOMMENDATION.REMOTE_ID))
            .where(METADATA_RECOMMENDATION.METADATA_ID.eq(id))
            .and(isCandidate)
            .orderBy(METADATA_RECOMMENDATION.POSITION)
            .limit(MAX_RELATED)
            .awaitInto()

    /** By shared genres and by the people that define a title. */
    suspend fun findSimilar(
        id: MetadataId,
        isCandidate: Condition,
        limit: Int,
    ): List<Metadata> {
        val isDefining = METADATA_CREDIT.ORDER
            .lt(LEAD_CAST)
            .or(METADATA_CREDIT.JOB.`in`(CreditJob.DIRECTOR, CreditJob.CREATOR))
        val metadataId = DSL.field(DSL.name("shared", "metadata_id"), METADATA.ID.dataType)
        val score = DSL.field(DSL.name("shared", "score"), Int::class.java)
        val shared = DSL
            .select(
                METADATA_CREDIT.METADATA_ID.`as`("metadata_id"),
                DSL.countDistinct(METADATA_CREDIT.PERSON_ID).times(PERSON_SCORE).`as`("score"),
            ).from(METADATA_CREDIT)
            .where(isDefining)
            .and(
                METADATA_CREDIT.PERSON_ID.`in`(
                    DSL
                        .select(METADATA_CREDIT.PERSON_ID)
                        .from(METADATA_CREDIT)
                        .where(METADATA_CREDIT.METADATA_ID.eq(id))
                        .and(isDefining),
                ),
            ).groupBy(METADATA_CREDIT.METADATA_ID)
            .unionAll(
                DSL
                    .select(METADATA_GENRE.METADATA_ID, DSL.countDistinct(METADATA_GENRE.GENRE_ID).times(GENRE_SCORE))
                    .from(METADATA_GENRE)
                    .where(
                        METADATA_GENRE.GENRE_ID.`in`(
                            DSL
                                .select(METADATA_GENRE.GENRE_ID)
                                .from(METADATA_GENRE)
                                .where(METADATA_GENRE.METADATA_ID.eq(id)),
                        ),
                    ).groupBy(METADATA_GENRE.METADATA_ID),
            ).asTable("shared")
        return db
            .select(METADATA)
            .from(shared)
            .join(METADATA)
            .on(METADATA.ID.eq(metadataId))
            .where(isCandidate)
            .groupBy(METADATA.ID)
            .having(DSL.sum(score).ge(BigDecimal(MIN_SIMILARITY)))
            .orderBy(DSL.sum(score).desc(), METADATA.TMDB_RATING.desc().nullsLast(), METADATA.ID)
            .limit(limit)
            .awaitInto()
    }
}
