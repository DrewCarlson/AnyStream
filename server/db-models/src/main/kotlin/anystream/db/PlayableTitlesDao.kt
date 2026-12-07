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
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaType
import anystream.models.Metadata
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.noCondition

/** @property total how many there are on all pages. */
class MetadataPage(
    val titles: List<Metadata>,
    val total: Int,
)

/** Searches by conditions that aren't known here, like those of a TV. */
@SingleIn(ServerScope::class)
@Inject
class PlayableTitlesDao(
    private val db: DSLContext,
) {
    /**
     * The movies, shows and episodes with something to play that match [condition] of [METADATA], by their title.
     *
     * @param libraryId Only those with a file in this library, null for all.
     */
    suspend fun find(
        condition: Condition,
        access: ContentAccess,
        libraryId: LibraryId?,
        offset: Int,
        limit: Int,
    ): MetadataPage {
        val isShow = METADATA.MEDIA_TYPE
            .eq(MediaType.TV_SHOW)
            .and(METADATA.ID.`in`(playableTitleIds(access)))
        val isVideo = METADATA.MEDIA_TYPE
            .`in`(MediaType.MOVIE, MediaType.TV_EPISODE)
            .and(METADATA.ID.`in`(playableIds(access)))
        val isInLibrary = libraryId
            ?.let { coalesce(METADATA.ROOT_ID, METADATA.ID).`in`(playableTitleIds(access, it)) }
            ?: noCondition()
        val matches = isShow.or(isVideo).and(isInLibrary).and(condition)
        val titles = db
            .selectFrom(METADATA)
            .where(matches)
            .orderBy(lower(coalesce(METADATA.SORT_TITLE, METADATA.TITLE)), METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.ID)
            .limit(limit)
            .offset(offset)
            .awaitInto<Metadata>()
        return MetadataPage(titles, db.fetchCountAsync(METADATA, matches))
    }
}
