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

import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.db.tables.references.TAG
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.TagType
import anystream.models.UserId
import anystream.models.api.PersonalStats
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.select

/** What a single user watched, for nobody else. */
@SingleIn(ServerScope::class)
@Inject
class PersonalStatsDao(
    private val db: DSLContext,
) {
    /**
     * With limits it leaves out titles that are gone, like [PlaybackHistoryDao.find].
     *
     * @param from the first day in [zone], null for no limit like [to], the last one.
     */
    suspend fun find(
        userId: UserId,
        access: ContentAccess,
        zone: TimeZone,
        from: LocalDate? = null,
        to: LocalDate? = null,
    ): PersonalStats {
        val genres = findGenres(userId)
        val plays = db
            .select(PLAYBACK_HISTORY, METADATA.ID)
            .from(PLAYBACK_HISTORY)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(PLAYBACK_HISTORY.METADATA_ID))
            .where(PLAYBACK_HISTORY.USER_ID.eq(userId), access.allowsTitle())
            .orderBy(PLAYBACK_HISTORY.STARTED_AT, PLAYBACK_HISTORY.ID)
            .fetchAsync()
            .await()
            .map { (entry, metadataId) ->
                val titleId = entry.showId ?: entry.metadataId
                Play(entry.toEntry(metadataId), entry.metadataId, entry.showId, genres[titleId].orEmpty())
            }
        return summarize(plays, zone, from, to)
    }

    private suspend fun findGenres(userId: UserId): Map<MetadataId, List<String>> {
        val titleIds = select(coalesce(PLAYBACK_HISTORY.SHOW_ID, PLAYBACK_HISTORY.METADATA_ID))
            .from(PLAYBACK_HISTORY)
            .where(PLAYBACK_HISTORY.USER_ID.eq(userId))
        return db
            .select(METADATA_GENRE.METADATA_ID, TAG.NAME)
            .from(METADATA_GENRE)
            .join(TAG)
            .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
            .where(TAG.TYPE.eq(TagType.GENRE), METADATA_GENRE.METADATA_ID.`in`(titleIds))
            .fetchAsync()
            .await()
            .groupBy({ it.value1()!! }, { it.value2()!! })
    }
}
