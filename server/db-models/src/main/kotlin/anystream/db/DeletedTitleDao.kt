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

import anystream.db.tables.references.DELETED_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.WantedFileState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import kotlin.time.Instant

/** Movies and episodes that have no file in any library, although there was one. */
class LostTitles(
    /** Somebody has deleted their files. */
    val deleted: Set<MetadataId>,
    /** The paths of files that weren't there at the last scan, of the others. They were deleted, or their disk is away. */
    val missing: Map<MetadataId, List<String>>,
)

/** What somebody has deleted, so that it doesn't come back without a person. */
@SingleIn(ServerScope::class)
@Inject
class DeletedTitleDao(
    private val db: DSLContext,
) {
    /** @param ids of movies and episodes. */
    suspend fun find(ids: Collection<MetadataId>): LostTitles {
        val paths = ids.distinct().chunked(WANTED_QUERY_IDS).flatMap { db.findVideoPaths(it) }
        val lost = ids.toSet() - paths.filter { it.isPresent }.mapTo(mutableSetOf()) { it.titleId }
        val deleted = db.findDeleted(lost)
        return LostTitles(
            deleted = deleted,
            missing = paths
                .filter { it.titleId in lost && it.titleId !in deleted }
                .groupBy({ it.titleId }, { it.path })
                .mapValues { (_, paths) -> paths.filterNotNull() },
        )
    }
}

private class VideoPath(
    val titleId: MetadataId,
    val path: String?,
    val isPresent: Boolean,
)

private fun isVideoOfTitle(): Condition = MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS).and(MEDIA_LINK.EXTRA_TYPE.isNull)

private suspend fun DSLContext.findVideoPaths(ids: List<MetadataId>): List<VideoPath> {
    val first = select(MEDIA_LINK.METADATA_ID, MEDIA_LINK.FILE_PATH, MEDIA_LINK.MISSING_SINCE)
        .from(MEDIA_LINK)
        .where(MEDIA_LINK.METADATA_ID.`in`(ids), isVideoOfTitle())
    val others = select(MEDIA_LINK_EPISODE.METADATA_ID, MEDIA_LINK.FILE_PATH, MEDIA_LINK.MISSING_SINCE)
        .from(MEDIA_LINK_EPISODE)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
        .where(MEDIA_LINK_EPISODE.METADATA_ID.`in`(ids), isVideoOfTitle())
    return listOf(first, others).flatMap { query ->
        query.fetchAsync().await().map { VideoPath(it.value1()!!, it.value2(), isPresent = it.value3() == null) }
    }
}

/** Of titles without a present file, those that the database knows to be deleted. */
private suspend fun DSLContext.findDeleted(ids: Collection<MetadataId>): Set<MetadataId> =
    ids.chunked(WANTED_QUERY_IDS).flatMapTo(mutableSetOf()) { chunk ->
        val deleted = select(DELETED_TITLE.METADATA_ID).from(DELETED_TITLE).where(DELETED_TITLE.METADATA_ID.`in`(chunk))
        val gone = select(WANTED_ITEM.METADATA_ID)
            .from(WANTED_ITEM)
            .where(WANTED_ITEM.METADATA_ID.`in`(chunk), WANTED_ITEM.FILE_STATE.eq(WantedFileState.GONE))
        deleted.awaitInto<MetadataId>() + gone.awaitInto<MetadataId>()
    }

/** Of any titles, without those whose files are only known to be missing. */
internal suspend fun DSLContext.findDeletedTitles(ids: Collection<MetadataId>): Set<MetadataId> = DeletedTitleDao(this).find(ids).deleted

/** Remembers the movies or episodes of videos whose records are removed in the same transaction. */
internal suspend fun DSLContext.rememberDeleted(
    links: Collection<MediaLinkId>,
    now: Instant,
) {
    links.chunked(WANTED_QUERY_IDS).forEach { ids ->
        val videos = select(MEDIA_LINK.ID).from(MEDIA_LINK).where(MEDIA_LINK.ID.`in`(ids), isVideoOfTitle())
        val first = select(MEDIA_LINK.METADATA_ID).from(MEDIA_LINK).where(MEDIA_LINK.ID.`in`(videos))
        val others = select(MEDIA_LINK_EPISODE.METADATA_ID).from(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(videos))
        select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_EPISODE))
            .and(METADATA.ID.`in`(first).or(METADATA.ID.`in`(others)))
            .awaitInto<MetadataId>()
            .forEach { id ->
                insertInto(DELETED_TITLE)
                    .set(DELETED_TITLE.METADATA_ID, id)
                    .set(DELETED_TITLE.DELETED_AT, now)
                    .onConflict(DELETED_TITLE.METADATA_ID)
                    .doUpdate()
                    .set(DELETED_TITLE.DELETED_AT, now)
                    .awaitFirstOrNull()
            }
    }
}
