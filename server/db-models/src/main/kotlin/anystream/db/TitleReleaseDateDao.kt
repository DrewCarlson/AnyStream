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

import anystream.db.tables.records.TitleReleaseDateRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.TITLE_RELEASE_DATE
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TitleReleaseDateRow
import anystream.models.WantedFileState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private val LOADING_TIME = 1.days

/** When movies appear in cinemas, on discs and so on. The dates come with the metadata. */
@SingleIn(ServerScope::class)
@Inject
class TitleReleaseDateDao(
    private val db: DSLContext,
) {
    /** The earliest first. Titles without any date aren't part of it. */
    suspend fun findAll(metadataIds: Collection<MetadataId>): Map<MetadataId, List<TitleReleaseDateRow>> =
        db
            .selectFrom(TITLE_RELEASE_DATE)
            .where(TITLE_RELEASE_DATE.METADATA_ID.`in`(metadataIds))
            .orderBy(TITLE_RELEASE_DATE.DATE, TITLE_RELEASE_DATE.TYPE, TITLE_RELEASE_DATE.COUNTRY)
            .awaitInto<TitleReleaseDateRow>()
            .groupBy { it.metadataId }

    /** Whether the movie is monitored and never had a file, so that its dates matter. */
    suspend fun isAwaited(metadataId: MetadataId): Boolean =
        db.fetchCountAsync(WANTED_ITEM, WANTED_ITEM.METADATA_ID.eq(metadataId), isAwaited()) > 0

    /** Titles that would be refreshed later than [at] are refreshed then. */
    suspend fun refreshBy(
        metadataIds: Collection<MetadataId>,
        at: Instant,
    ) {
        db
            .update(METADATA)
            .set(METADATA.NEXT_REFRESH_AT, at.toEpochMilliseconds())
            .where(METADATA.ID.`in`(metadataIds), METADATA.NEXT_REFRESH_AT.gt(at.toEpochMilliseconds()))
            .awaitFirstOrNull()
    }

    /**
     * Movies whose dates were never loaded are refreshed within a day, one after the other and those that somebody waits for
     * first. Those that are due by then anyway keep their time.
     *
     * @return how many were moved.
     */
    suspend fun spreadFirstLoading(now: Instant): Int =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isLoaded = select(TITLE_SEARCH_INFO.METADATA_ID).from(TITLE_SEARCH_INFO).where(TITLE_SEARCH_INFO.DATES_LOADED_AT.isNotNull)
            val awaited = select(WANTED_ITEM.METADATA_ID).from(WANTED_ITEM).where(isAwaited())
            val ids = tx
                .select(METADATA.ID)
                .from(METADATA)
                .where(
                    METADATA.MEDIA_TYPE.eq(MediaType.MOVIE),
                    METADATA.REMOTE_ID.isNotNull,
                    METADATA.NEXT_REFRESH_AT.gt((now + LOADING_TIME).toEpochMilliseconds()),
                    METADATA.ID.notIn(isLoaded),
                ).orderBy(field(METADATA.ID.`in`(awaited)).desc(), METADATA.CREATED_AT.desc(), METADATA.ID)
                .awaitInto<MetadataId>()
            ids.forEachIndexed { index, id ->
                val at = now + LOADING_TIME * (index + 1) / ids.size
                tx
                    .update(METADATA)
                    .set(METADATA.NEXT_REFRESH_AT, at.toEpochMilliseconds())
                    .where(METADATA.ID.eq(id))
                    .awaitFirstOrNull()
            }
            ids.size
        }

    private fun isAwaited(): Condition =
        WANTED_ITEM.FILE_STATE.eq(WantedFileState.NONE).and(
            exists(
                selectOne()
                    .from(WANTED_VERSION)
                    .where(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID), WANTED_VERSION.IS_MONITORED.isTrue),
            ),
        )
}

/**
 * Part of the transaction that writes the metadata. Of several dates with the same type and country, the earliest counts.
 *
 * @param dates all of the title.
 */
fun DSLContext.replaceReleaseDates(
    metadataId: MetadataId,
    dates: List<TitleReleaseDateRow>,
) {
    deleteFrom(TITLE_RELEASE_DATE).where(TITLE_RELEASE_DATE.METADATA_ID.eq(metadataId)).execute()
    val earliest = dates.sortedBy { it.date }.distinctBy { it.type to it.country }
    batchInsert(earliest.map(::TitleReleaseDateRecord)).execute()
}
