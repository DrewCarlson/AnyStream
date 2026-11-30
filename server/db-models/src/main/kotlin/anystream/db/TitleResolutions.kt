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
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.StreamEncodingType
import anystream.models.VideoResolution
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.not
import org.jooq.impl.DSL.select

/** Movies and shows with a file in [resolution] that the user can see. */
internal fun titleIdsIn(
    resolution: VideoResolution,
    access: ContentAccess,
    libraryId: LibraryId?,
): Select<Record1<MetadataId?>> {
    val higher = VideoResolution.entries.getOrNull(resolution.ordinal - 1)
    return select(coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID))
        .from(STREAM_ENCODING)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
        .where(
            isVideo(access, libraryId),
            isAtLeast(resolution),
            if (higher == null) noCondition() else not(isAtLeast(higher)),
            // Null in a list would make every other comparison with it unknown.
            coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID).isNotNull,
        )
}

/** Those of all files in a library, the highest first. */
internal suspend fun DSLContext.findResolutions(
    libraryId: LibraryId,
    access: ContentAccess,
): List<VideoResolution> =
    selectDistinct(STREAM_ENCODING.WIDTH, STREAM_ENCODING.HEIGHT)
        .from(STREAM_ENCODING)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
        .where(isVideo(access, libraryId), MEDIA_LINK.METADATA_ID.isNotNull)
        .fetchAsync()
        .await()
        .map { (width, height) -> VideoResolution.of(width!!, height!!) }
        .distinct()
        .sorted()

private fun isAtLeast(resolution: VideoResolution): Condition =
    STREAM_ENCODING.WIDTH.ge(resolution.minWidth).or(STREAM_ENCODING.HEIGHT.ge(resolution.minHeight))

private fun isVideo(
    access: ContentAccess,
    libraryId: LibraryId?,
): Condition =
    STREAM_ENCODING.TYPE
        .eq(StreamEncodingType.VIDEO)
        .and(STREAM_ENCODING.WIDTH.isNotNull)
        .and(STREAM_ENCODING.HEIGHT.isNotNull)
        .and(isPlayable(access, libraryId))
