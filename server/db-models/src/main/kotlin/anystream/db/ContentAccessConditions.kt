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

import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.WANTED_VERSION
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MetadataId
import org.jooq.Condition
import org.jooq.Field
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne

/**
 * Restricts a query of [METADATA] to the titles that the user can see. Seasons and episodes are as visible as
 * their show. With a limit to libraries, a title needs a file in one of them, which can be missing, or is wanted there.
 */
fun ContentAccess.allowsTitle(): Condition {
    val titleId = coalesce(METADATA.ROOT_ID, METADATA.ID)
    val file = MEDIA_LINK.`as`("title_file")
    val hasFile = libraryIds?.let { ids ->
        exists(
            selectOne()
                .from(file)
                .join(DIRECTORY)
                .on(DIRECTORY.ID.eq(file.DIRECTORY_ID))
                .where(
                    file.METADATA_ID.eq(titleId).or(file.ROOT_METADATA_ID.eq(titleId)),
                    file.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                    file.EXTRA_TYPE.isNull,
                    DIRECTORY.LIBRARY_ID.`in`(ids),
                ),
        ).or(
            exists(
                selectOne()
                    .from(WANTED_VERSION)
                    .where(WANTED_VERSION.METADATA_ID.eq(titleId), WANTED_VERSION.LIBRARY_ID.`in`(ids)),
            ),
        )
    }
    return allowsAge(titleId).and(hasFile ?: noCondition())
}

/** Restricts a query of [METADATA] to titles that were only added to be downloaded, and don't have a file yet. */
internal fun isOnlyWanted(): Condition {
    val file = MEDIA_LINK.`as`("wanted_file")
    return exists(selectOne().from(WANTED_VERSION).where(WANTED_VERSION.METADATA_ID.eq(METADATA.ID))).andNotExists(
        selectOne()
            .from(file)
            .where(
                file.METADATA_ID.eq(METADATA.ID).or(file.ROOT_METADATA_ID.eq(METADATA.ID)),
                file.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                file.EXTRA_TYPE.isNull,
            ),
    )
}

/** Restricts a query of [MEDIA_LINK] to the files that the user can see. */
fun ContentAccess.allowsFile(): Condition {
    val isInLibrary = libraryIds?.let { ids ->
        MEDIA_LINK.DIRECTORY_ID.`in`(select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.`in`(ids)))
    }
    return allowsAge(coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID)).and(isInLibrary ?: noCondition())
}

/**
 * Restricts a query of downloads and what belongs to them. Those without a library or title are only for users without
 * limits, as nobody knows what they are.
 *
 * @param titleId of the movie or show.
 */
internal fun ContentAccess.allowsDownload(
    libraryId: Field<LibraryId?>,
    titleId: Field<MetadataId?>,
): Condition = allowsAge(titleId).and(libraryIds?.let(libraryId::`in`) ?: noCondition())

private fun ContentAccess.allowsAge(titleId: Field<MetadataId?>): Condition {
    val maxAge = maxAge ?: return noCondition()
    val title = METADATA.`as`("rated_title")
    return exists(
        selectOne()
            .from(title)
            .where(
                title.ID.eq(titleId),
                if (allowsUnrated) title.MIN_AGE.le(maxAge).or(title.MIN_AGE.isNull) else title.MIN_AGE.le(maxAge),
            ),
    )
}
