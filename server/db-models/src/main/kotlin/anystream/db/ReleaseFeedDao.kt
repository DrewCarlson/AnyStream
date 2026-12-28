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

import anystream.db.tables.records.ReleaseFeedRecord
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.RELEASE_FEED
import anystream.db.tables.references.TAG
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.ReleaseFeedRow
import anystream.models.TagType
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext

private const val KNOWN_ID_COUNT = 500

/** The number of the genre in the metadata, whose name depends on the language. */
private const val ANIMATION = 16
private const val JAPANESE = "ja"

/** How far the newest releases of each site were read. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseFeedDao(
    private val db: DSLContext,
) {
    suspend fun findAll(): List<ReleaseFeedRow> = db.selectFrom(RELEASE_FEED).awaitInto()

    /** Adds or replaces it. Of the known ids, which start with the newest, only the first ones are kept. */
    suspend fun save(feed: ReleaseFeedRow) {
        val record = ReleaseFeedRecord(feed.copy(knownIds = feed.knownIds.take(KNOWN_ID_COUNT)))
        db
            .insertInto(RELEASE_FEED)
            .set(record)
            .onConflict(RELEASE_FEED.PROVIDER_ID, RELEASE_FEED.CATEGORY)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** The wanted titles from Japan that are animated. */
    suspend fun findAnime(): Set<MetadataId> =
        db
            .selectDistinct(WANTED_VERSION.METADATA_ID)
            .from(WANTED_VERSION)
            .join(TITLE_SEARCH_INFO)
            .on(TITLE_SEARCH_INFO.METADATA_ID.eq(WANTED_VERSION.METADATA_ID))
            .join(METADATA_GENRE)
            .on(METADATA_GENRE.METADATA_ID.eq(WANTED_VERSION.METADATA_ID))
            .join(TAG)
            .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
            .where(TITLE_SEARCH_INFO.ORIGINAL_LANGUAGE.eq(JAPANESE), TAG.TYPE.eq(TagType.GENRE), TAG.TMDB_ID.eq(ANIMATION))
            .awaitInto<MetadataId>()
            .toSet()
}
