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
import anystream.db.util.awaitFirstOrNull
import anystream.models.ContentAccess
import anystream.models.HDR_TRANSFERS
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
import org.jooq.impl.DSL.greatest
import org.jooq.impl.DSL.least
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.not
import org.jooq.impl.DSL.select

/** Movies and shows with a file that the user can see in [resolution], and in HDR or not. Null for any. */
internal fun titleIdsIn(
    resolution: VideoResolution?,
    isHdr: Boolean?,
    access: ContentAccess,
    libraryId: LibraryId?,
): Select<Record1<MetadataId?>> {
    val higher = resolution?.let { VideoResolution.entries.getOrNull(it.ordinal - 1) }
    return select(coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID))
        .from(STREAM_ENCODING)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
        .where(
            isVideo(access, libraryId),
            if (resolution == null) noCondition() else isAtLeast(resolution),
            if (higher == null) noCondition() else not(isAtLeast(higher)),
            when (isHdr) {
                null -> noCondition()
                true -> isInHdr()
                false -> STREAM_ENCODING.COLOR_TRANSFER.isNull.or(not(isInHdr()))
            },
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

/** Whether there is a file in HDR in the library. */
internal suspend fun DSLContext.hasHdr(
    libraryId: LibraryId,
    access: ContentAccess,
): Boolean =
    selectOne()
        .from(STREAM_ENCODING)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
        .where(isVideo(access, libraryId), MEDIA_LINK.METADATA_ID.isNotNull, isInHdr())
        .limit(1)
        .awaitFirstOrNull() != null

private fun isInHdr(): Condition = STREAM_ENCODING.COLOR_TRANSFER.`in`(HDR_TRANSFERS)

/** Like [VideoResolution.of]. */
private fun isAtLeast(resolution: VideoResolution): Condition =
    greatest(STREAM_ENCODING.WIDTH, STREAM_ENCODING.HEIGHT)
        .ge(resolution.minWidth)
        .or(least(STREAM_ENCODING.WIDTH, STREAM_ENCODING.HEIGHT).ge(resolution.minHeight))

private fun isVideo(
    access: ContentAccess,
    libraryId: LibraryId?,
): Condition =
    STREAM_ENCODING.TYPE
        .eq(StreamEncodingType.VIDEO)
        .and(STREAM_ENCODING.WIDTH.isNotNull)
        .and(STREAM_ENCODING.HEIGHT.isNotNull)
        .and(isPlayable(access, libraryId))
