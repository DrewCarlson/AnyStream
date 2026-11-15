/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.WatchedMedia
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Instant

/** The titles that users watched to the end. */
@SingleIn(ServerScope::class)
@Inject
class WatchedMediaDao(
    private val db: DSLContext,
) {
    suspend fun markWatched(
        userId: UserId,
        metadataId: MetadataId,
        watchedAt: Instant = Clock.System.now(),
    ) {
        db
            .insertInto(WATCHED_MEDIA)
            .set(WATCHED_MEDIA.USER_ID, userId)
            .set(WATCHED_MEDIA.METADATA_ID, metadataId)
            .set(WATCHED_MEDIA.WATCHED_AT, watchedAt)
            .onConflict(WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID)
            .doUpdate()
            .set(WATCHED_MEDIA.WATCHED_AT, watchedAt)
            .where(WATCHED_MEDIA.WATCHED_AT.lt(watchedAt))
            .awaitFirstOrNull()
    }

    suspend fun findWatchedAt(
        userId: UserId,
        metadataIds: List<MetadataId>,
    ): Map<MetadataId, Instant> {
        if (metadataIds.isEmpty()) return emptyMap()
        return db
            .selectFrom(WATCHED_MEDIA)
            .where(
                WATCHED_MEDIA.USER_ID.eq(userId),
                WATCHED_MEDIA.METADATA_ID.`in`(metadataIds),
            ).awaitInto<WatchedMedia>()
            .associate { it.metadataId to it.watchedAt }
    }
}
