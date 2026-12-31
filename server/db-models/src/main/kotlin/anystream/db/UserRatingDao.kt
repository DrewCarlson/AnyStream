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
import anystream.db.tables.references.USER_RATING
import anystream.db.util.awaitFirst
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AverageRating
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import org.jooq.impl.DSL.avg
import org.jooq.impl.DSL.count
import kotlin.time.Clock

private val RATED_TYPES = listOf(MediaType.MOVIE, MediaType.TV_SHOW, MediaType.BOOK, MediaType.AUDIOBOOK, MediaType.MUSIC_ALBUM)

/** What users think of movies, shows, books and albums, from 1 to 10. */
@SingleIn(ServerScope::class)
@Inject
class UserRatingDao(
    private val db: DSLContext,
) {
    suspend fun find(
        userId: UserId,
        metadataId: MetadataId,
    ): Int? =
        db
            .select(USER_RATING.RATING)
            .from(USER_RATING)
            .where(USER_RATING.USER_ID.eq(userId), USER_RATING.METADATA_ID.eq(metadataId))
            .awaitFirstOrNullInto()

    /** Of all users, null when nobody has rated it. */
    suspend fun findAverage(metadataId: MetadataId): AverageRating? {
        val (average, count) = db
            .select(avg(USER_RATING.RATING), count())
            .from(USER_RATING)
            .where(USER_RATING.METADATA_ID.eq(metadataId))
            .awaitFirst()
        return average?.let { AverageRating(it.toDouble(), count) }
    }

    /**
     * @param rating null to forget it.
     * @return whether [metadataId] is a movie, show, book or album that the user can see.
     */
    suspend fun set(
        userId: UserId,
        metadataId: MetadataId,
        rating: Int?,
        access: ContentAccess,
    ): Boolean {
        val isKnown = db.fetchCountAsync(
            METADATA,
            METADATA.ID.eq(metadataId),
            METADATA.MEDIA_TYPE.`in`(RATED_TYPES),
            access.allowsTitle(),
        ) > 0
        if (!isKnown) return false
        if (rating == null) {
            db
                .deleteFrom(USER_RATING)
                .where(USER_RATING.USER_ID.eq(userId), USER_RATING.METADATA_ID.eq(metadataId))
                .awaitFirstOrNull()
            return true
        }
        val now = Clock.System.now()
        db
            .insertInto(USER_RATING)
            .set(USER_RATING.USER_ID, userId)
            .set(USER_RATING.METADATA_ID, metadataId)
            .set(USER_RATING.RATING, rating)
            .set(USER_RATING.RATED_AT, now)
            .onDuplicateKeyUpdate()
            .set(USER_RATING.RATING, rating)
            .set(USER_RATING.RATED_AT, now)
            .awaitFirstOrNull()
        return true
    }
}
