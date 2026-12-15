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
import anystream.db.tables.references.STREAM_ENCODING
import anystream.db.util.awaitInto
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.StreamEncodingType
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.select

/** The languages of all audio tracks as the files name them, one language can have several codes. */
internal suspend fun DSLContext.findAudioLanguages(
    libraryId: LibraryId?,
    access: ContentAccess,
): List<String> =
    selectDistinct(STREAM_ENCODING.LANGUAGE)
        .from(STREAM_ENCODING)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
        .where(isAudio(access, libraryId), STREAM_ENCODING.LANGUAGE.isNotNull, MEDIA_LINK.METADATA_ID.isNotNull)
        .awaitInto()

/** Movies and shows with an audio track in one of the [languages] that the user can see. */
internal fun titleIdsWithAudio(
    languages: List<String>,
    access: ContentAccess,
    libraryId: LibraryId?,
): Select<Record1<MetadataId?>> =
    select(coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID))
        .from(STREAM_ENCODING)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
        .where(
            isAudio(access, libraryId),
            STREAM_ENCODING.LANGUAGE.`in`(languages),
            coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID).isNotNull,
        )

private fun isAudio(
    access: ContentAccess,
    libraryId: LibraryId?,
): Condition = STREAM_ENCODING.TYPE.eq(StreamEncodingType.AUDIO).and(isPlayable(access, libraryId))
