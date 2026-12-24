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

import anystream.data.isMarked
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.USER_CINEMA_MODE
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.ExtraType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.CinemaVideo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.min
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.rand
import org.jooq.impl.DSL.selectOne

/** Who sees trailers before a movie, and which. */
@SingleIn(ServerScope::class)
@Inject
class CinemaDao(
    private val db: DSLContext,
) {
    suspend fun isOn(userId: UserId): Boolean = db.fetchCountAsync(USER_CINEMA_MODE, USER_CINEMA_MODE.USER_ID.eq(userId)) > 0

    suspend fun setOn(
        userId: UserId,
        isOn: Boolean,
    ) {
        if (isOn) {
            db
                .insertInto(USER_CINEMA_MODE)
                .set(USER_CINEMA_MODE.USER_ID, userId)
                .onConflictDoNothing()
                .awaitFirstOrNull()
        } else {
            db.deleteFrom(USER_CINEMA_MODE).where(USER_CINEMA_MODE.USER_ID.eq(userId)).awaitFirstOrNull()
        }
    }

    /**
     * Trailers of other movies with a file that the user has neither watched nor started, one for each in random order.
     *
     * @param minAge of the movie [before] which they play. None is rated for older people, as children can watch too.
     */
    suspend fun findTrailers(
        userId: UserId,
        before: MetadataId,
        minAge: Int?,
        access: ContentAccess,
        limit: Int,
    ): List<CinemaVideo> {
        val isStarted = selectOne()
            .from(PLAYBACK_STATE)
            .where(PLAYBACK_STATE.USER_ID.eq(userId), PLAYBACK_STATE.METADATA_ID.eq(METADATA.ID))
        return db
            .select(min(MEDIA_LINK.ID), METADATA.TITLE)
            .from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.ROOT_METADATA_ID))
            .where(
                MEDIA_LINK.EXTRA_TYPE.eq(ExtraType.TRAILER.name),
                MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO),
                isPresent(),
                access.allowsFile(),
                METADATA.MEDIA_TYPE.eq(MediaType.MOVIE),
                METADATA.ID.ne(before),
                if (minAge == null) noCondition() else METADATA.MIN_AGE.isNull.or(METADATA.MIN_AGE.le(minAge)),
                hasTitleFile(access),
                isMarked(userId, METADATA.ID).not(),
                notExists(isStarted),
            ).groupBy(METADATA.ID, METADATA.TITLE)
            .orderBy(rand())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { (id, title) -> CinemaVideo(id!!, title) }
    }
}
