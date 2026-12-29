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

import anystream.db.tables.references.JOB
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_IMAGE
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.selectOne
import kotlin.time.Instant

/** The place of a title among all of them, by when it was added. */
data class TitlePosition(
    val addedAt: Instant,
    val id: MetadataId,
)

/** Which movies and shows have a logo, and which could get one. */
@SingleIn(ServerScope::class)
@Inject
class TitleLogoDao(
    private val db: DSLContext,
) {
    suspend fun findWithLogo(ids: Collection<MetadataId>): Set<MetadataId> {
        if (ids.isEmpty()) return emptySet()
        return db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.ID.`in`(ids), exists(selectLogo()))
            .awaitInto<MetadataId>()
            .toSet()
    }

    /** Titles of a provider without a logo that were added after [position], the oldest first. */
    suspend fun findAfter(
        position: TitlePosition,
        addedBefore: Instant,
        limit: Int,
    ): List<TitlePosition> {
        val isLater = METADATA.CREATED_AT
            .gt(position.addedAt)
            .or(METADATA.CREATED_AT.eq(position.addedAt).and(METADATA.ID.gt(position.id)))
        return find(isLater.and(METADATA.CREATED_AT.lt(addedBefore)), isNewestFirst = false, limit)
    }

    /** Those that were added before [position], or all when it is null, the newest first. */
    suspend fun findBefore(
        position: TitlePosition?,
        limit: Int,
    ): List<TitlePosition> {
        val isEarlier = position?.let {
            METADATA.CREATED_AT.lt(it.addedAt).or(METADATA.CREATED_AT.eq(it.addedAt).and(METADATA.ID.lt(it.id)))
        }
        return find(isEarlier, isNewestFirst = true, limit)
    }

    private suspend fun find(
        condition: Condition?,
        isNewestFirst: Boolean,
        limit: Int,
    ): List<TitlePosition> {
        val order = listOf(METADATA.CREATED_AT, METADATA.ID).map { if (isNewestFirst) it.desc() else it.asc() }
        return db
            .select(METADATA.CREATED_AT, METADATA.ID)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW), METADATA.REMOTE_ID.isNotNull, notExists(selectLogo()))
            .and(condition ?: noCondition())
            .orderBy(order)
            .limit(limit)
            .fetchAsync()
            .await()
            .map { (addedAt, id) -> TitlePosition(addedAt!!, id!!) }
    }

    /** Whether files are scanned, or details and pictures of titles are loaded right now. */
    suspend fun isLibraryBusy(now: Instant): Boolean =
        db.fetchCountAsync(
            JOB,
            JOB.STATE.`in`("PENDING", "RUNNING"),
            JOB.NEXT_ATTEMPT_AT.le(now.toEpochMilliseconds()),
        ) > 0

    /** Those that somebody uploaded or chose before are only shown while they are chosen. */
    private fun selectLogo() =
        selectOne()
            .from(METADATA_IMAGE)
            .where(
                METADATA_IMAGE.METADATA_ID.eq(METADATA.ID),
                METADATA_IMAGE.IMAGE_TYPE.eq(ImageType.LOGO.name),
                METADATA_IMAGE.SOURCE
                    .ne("user")
                    .or(METADATA_IMAGE.SELECTED.isTrue)
                    .or(METADATA_IMAGE.LOCAL_PATH.isNotNull),
            )
}
