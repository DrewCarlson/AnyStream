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

import anystream.data.hasFile
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.SEARCHABLE_CONTENT
import anystream.db.tables.references.SEARCHABLE_PERSON
import anystream.db.tables.references.TAG
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Person
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record
import org.jooq.TableField
import org.jooq.impl.DSL
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.condition
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne

@SingleIn(ServerScope::class)
@Inject
class SearchableContentDao(
    private val db: DSLContext,
) {
    @Suppress("PrivatePropertyName")
    private val RANK = DSL.field("rank")

    /** Titles with something to play that the user can see. */
    suspend fun search(
        query: String,
        type: MediaType,
        limit: Int,
        access: ContentAccess,
    ): List<MetadataId> {
        val id = SEARCHABLE_CONTENT.ID.coerce(METADATA.ID)
        // Only looks at the files of the matches.
        val isPlayable = when (type) {
            MediaType.MOVIE,
            MediaType.TV_SHOW,
            MediaType.MUSIC_ALBUM,
            MediaType.AUDIOBOOK,
            MediaType.BOOK,
            -> hasTitleFile(access, titleId = id)

            MediaType.MUSIC_ARTIST -> hasAlbum(id, access)

            else -> hasFile(id, access)
        }
        return db
            .select(SEARCHABLE_CONTENT.ID)
            .from(SEARCHABLE_CONTENT)
            .where(
                SEARCHABLE_CONTENT.CONTENT.match(query),
                SEARCHABLE_CONTENT.MEDIA_TYPE.eq(type),
                isPlayable,
            ).orderBy(RANK)
            .limit(limit)
            .awaitInto()
    }

    /** People with something to play that the user can see, those with the most titles first. */
    suspend fun searchPeople(
        query: String,
        limit: Int,
        access: ContentAccess,
    ): List<Person> {
        val titleId = coalesce(METADATA.ROOT_ID, METADATA.ID)
        return db
            .select(TAG.ID, TAG.NAME, TAG.TMDB_ID)
            .from(TAG)
            .join(METADATA_CREDIT)
            .on(METADATA_CREDIT.PERSON_ID.eq(TAG.ID))
            .join(METADATA)
            .on(METADATA.ID.eq(METADATA_CREDIT.METADATA_ID))
            .where(
                TAG.ID.`in`(
                    select(SEARCHABLE_PERSON.ID.coerce(TAG.ID))
                        .from(SEARCHABLE_PERSON)
                        .where(SEARCHABLE_PERSON.NAME.match(query)),
                ),
                hasTitleFile(access, titleId = titleId),
            ).groupBy(TAG.ID)
            .orderBy(countDistinct(titleId).desc(), TAG.NAME, TAG.ID)
            .limit(limit)
            .awaitInto()
    }

    private fun hasAlbum(
        artistId: Field<MetadataId?>,
        access: ContentAccess,
    ): Condition =
        exists(
            selectOne()
                .from(METADATA)
                .where(
                    METADATA.PARENT_ID.eq(artistId),
                    METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ALBUM),
                    hasTitleFile(access),
                ),
        )
}

private fun <X : Record> TableField<X, String?>.match(text: String): Condition {
    return condition("{0} MATCH {1}", this, text)
}
