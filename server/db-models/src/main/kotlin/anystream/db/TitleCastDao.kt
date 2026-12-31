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

import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.TITLE_CAST_REQUEST
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TitleCastRequestRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.selectOne
import kotlin.time.Clock
import kotlin.time.Instant

/** Titles that wait for their voice actors, also after a restart. */
@SingleIn(ServerScope::class)
@Inject
class TitleCastDao(
    private val db: DSLContext,
) {
    /** Starts from the beginning when the title waits already. */
    suspend fun request(
        metadataId: MetadataId,
        at: Instant = Clock.System.now(),
    ) = db.save(metadataId, at)

    /** The same for all anime in the libraries, when other voice actors are wanted. */
    suspend fun requestAll(at: Instant = Clock.System.now()) {
        val hasFile = MEDIA_LINK.METADATA_ID.eq(METADATA.ID).or(MEDIA_LINK.ROOT_METADATA_ID.eq(METADATA.ID))
        val ids = db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW))
            .andExists(selectOne().from(MEDIA_LINK).where(hasFile))
            .awaitInto<MetadataId>()
        val anime = db.findAnimeStates(ids).filterValues { it.isAnime }.keys
        db.transactionCoroutine { configuration -> anime.forEach { configuration.dsl().save(it, at) } }
    }

    /** The one that waits the longest. */
    suspend fun findDue(now: Instant): TitleCastRequestRow? =
        db
            .selectFrom(TITLE_CAST_REQUEST)
            .where(TITLE_CAST_REQUEST.DUE_AT.le(now))
            .orderBy(TITLE_CAST_REQUEST.DUE_AT)
            .limit(1)
            .awaitFirstOrNullInto()

    /** Changes nothing when the title was requested again since, or is gone. */
    suspend fun postpone(
        request: TitleCastRequestRow,
        until: Instant,
    ) {
        db
            .update(TITLE_CAST_REQUEST)
            .set(TITLE_CAST_REQUEST.DUE_AT, until)
            .set(TITLE_CAST_REQUEST.ATTEMPTS, request.attempts + 1)
            .where(isUnchanged(request))
            .awaitFirstOrNull()
    }

    /** The title doesn't wait anymore, unless it was requested again since. */
    suspend fun finish(request: TitleCastRequestRow) {
        db.deleteFrom(TITLE_CAST_REQUEST).where(isUnchanged(request)).awaitFirstOrNull()
    }

    private fun isUnchanged(request: TitleCastRequestRow): Condition =
        TITLE_CAST_REQUEST.METADATA_ID
            .eq(request.metadataId)
            .and(TITLE_CAST_REQUEST.DUE_AT.eq(request.dueAt))
            .and(TITLE_CAST_REQUEST.ATTEMPTS.eq(request.attempts))

    suspend fun delete(metadataId: MetadataId) {
        db
            .deleteFrom(TITLE_CAST_REQUEST)
            .where(TITLE_CAST_REQUEST.METADATA_ID.eq(metadataId))
            .awaitFirstOrNull()
    }

    private suspend fun DSLContext.save(
        metadataId: MetadataId,
        dueAt: Instant,
    ) {
        this
            .insertInto(TITLE_CAST_REQUEST)
            .set(TITLE_CAST_REQUEST.METADATA_ID, metadataId)
            .set(TITLE_CAST_REQUEST.DUE_AT, dueAt)
            .set(TITLE_CAST_REQUEST.ATTEMPTS, 0)
            .onConflict(TITLE_CAST_REQUEST.METADATA_ID)
            .doUpdate()
            .set(TITLE_CAST_REQUEST.DUE_AT, dueAt)
            .set(TITLE_CAST_REQUEST.ATTEMPTS, 0)
            .awaitFirstOrNull()
    }
}
