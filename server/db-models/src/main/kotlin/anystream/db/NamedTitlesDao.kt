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
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.min
import org.jooq.impl.DSL.select

/** What names a movie or an episode. */
data class NamedTitle(
    val id: MetadataId,
    val type: MediaType,
    val name: String,
    val showName: String?,
    val season: Int?,
    val episode: Int?,
)

/** Finds titles for the server itself, also those that some users can't see. */
@SingleIn(ServerScope::class)
@Inject
class NamedTitlesDao(
    private val db: DSLContext,
) {
    suspend fun find(id: MetadataId): NamedTitle? = find(METADATA.ID.eq(id)).firstOrNull()

    /** Movies and episodes whose first file was ready after [after] and not later than [until], in milliseconds. */
    suspend fun findAdded(
        after: Long,
        until: Long,
    ): List<NamedTitle> {
        // Usually nothing is new, and the query below reads all files.
        val isNew = MEDIA_LINK.FIRST_READY_AT.gt(after).and(MEDIA_LINK.FIRST_READY_AT.le(until))
        if (db.fetchCountAsync(MEDIA_LINK, isNew) == 0) return emptyList()
        val files = select(MEDIA_LINK.METADATA_ID.`as`("title_id"), MEDIA_LINK.FIRST_READY_AT.`as`("ready_at"))
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.FIRST_READY_AT.isNotNull, MEDIA_LINK.METADATA_ID.isNotNull)
            .unionAll(
                select(MEDIA_LINK_EPISODE.METADATA_ID, MEDIA_LINK.FIRST_READY_AT)
                    .from(MEDIA_LINK_EPISODE)
                    .join(MEDIA_LINK)
                    .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
                    .where(MEDIA_LINK.FIRST_READY_AT.isNotNull),
            ).asTable("files")
        val titleId = files.field("title_id", METADATA.ID.dataType)!!
        val firstReadyAt = min(files.field("ready_at", MEDIA_LINK.FIRST_READY_AT.dataType)!!)
        val isAdded = METADATA.ID.`in`(
            select(titleId)
                .from(files)
                .groupBy(titleId)
                .having(firstReadyAt.gt(after), firstReadyAt.le(until)),
        )
        // Music has files too.
        return find(isAdded.and(METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_EPISODE)))
    }

    private suspend fun find(condition: Condition): List<NamedTitle> {
        val show = METADATA.`as`("show")
        return db
            .select(METADATA.ID, METADATA.MEDIA_TYPE, METADATA.TITLE, show.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX)
            .from(METADATA)
            .leftJoin(show)
            .on(show.ID.eq(METADATA.ROOT_ID))
            .where(condition)
            .orderBy(show.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.TITLE)
            .fetchAsync()
            .await()
            .map { (id, type, name, showName, season, episode) ->
                NamedTitle(id!!, type!!, name.orEmpty(), showName, season, episode)
            }
    }
}
