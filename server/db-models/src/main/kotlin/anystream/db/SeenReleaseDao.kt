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
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.RELEASE_SEARCH_RESULT
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.ReleaseSearchRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.selectOne

/** Releases that the server has found for titles, whatever has become of them. */
@SingleIn(ServerScope::class)
@Inject
class SeenReleaseDao(
    private val db: DSLContext,
) {
    /** Those that have found something for a movie or a show, the newest first. */
    suspend fun findSearches(
        type: MediaType,
        limit: Int,
    ): List<ReleaseSearchRow> =
        db
            .select(RELEASE_SEARCH.asterisk())
            .from(RELEASE_SEARCH)
            .join(METADATA)
            .on(METADATA.ID.eq(RELEASE_SEARCH.METADATA_ID))
            .where(
                METADATA.MEDIA_TYPE.eq(type),
                exists(selectOne().from(RELEASE_SEARCH_RESULT).where(RELEASE_SEARCH_RESULT.SEARCH_ID.eq(RELEASE_SEARCH.ID))),
            ).orderBy(RELEASE_SEARCH.SEARCHED_AT.desc(), RELEASE_SEARCH.ID)
            .limit(limit)
            .awaitInto()

    /** The newest first. */
    suspend fun findSearchesOf(titleId: MetadataId): List<ReleaseSearchRow> =
        db
            .selectFrom(RELEASE_SEARCH)
            .where(RELEASE_SEARCH.METADATA_ID.eq(titleId))
            .orderBy(RELEASE_SEARCH.SEARCHED_AT.desc(), RELEASE_SEARCH.ID)
            .awaitInto()

    suspend fun findResults(searches: Collection<ReleaseSearchId>): List<ReleaseSearchResultRow> =
        searches.distinct().chunked(WANTED_QUERY_IDS).flatMap { some ->
            db
                .selectFrom(RELEASE_SEARCH_RESULT)
                .where(RELEASE_SEARCH_RESULT.SEARCH_ID.`in`(some))
                .orderBy(RELEASE_SEARCH_RESULT.POSITION)
                .awaitInto<ReleaseSearchResultRow>()
        }
}
