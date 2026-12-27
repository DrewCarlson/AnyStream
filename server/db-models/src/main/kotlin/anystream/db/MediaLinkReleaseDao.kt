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

import anystream.db.tables.records.MediaLinkReleaseRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.select

/** A video that a new one may replace. */
class ReplaceableFile(
    val link: MediaLink,
    /** All movies or episodes in it. */
    val titleIds: Set<MetadataId>,
    /** Null when it wasn't imported by the server. */
    val release: MediaLinkReleaseRow?,
)

/** From which releases files are. Files are added by [MediaLinkDao.registerFile], and forgotten by [MediaLinkDao.replaceFile]. */
@SingleIn(ServerScope::class)
@Inject
class MediaLinkReleaseDao(
    private val db: DSLContext,
) {
    suspend fun find(mediaLinkId: MediaLinkId): MediaLinkReleaseRow? = findAll(listOf(mediaLinkId)).firstOrNull()

    suspend fun findAll(mediaLinkIds: Collection<MediaLinkId>): List<MediaLinkReleaseRow> =
        db.selectFrom(MEDIA_LINK_RELEASE).where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.`in`(mediaLinkIds)).awaitInto()

    suspend fun save(release: MediaLinkReleaseRow) {
        val record = MediaLinkReleaseRecord(release)
        db
            .insertInto(MEDIA_LINK_RELEASE)
            .set(record)
            .onConflict(MEDIA_LINK_RELEASE.MEDIA_LINK_ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** The present videos of a library with any of the movies or episodes, without extras. */
    suspend fun findVideos(
        libraryId: LibraryId,
        titleIds: Collection<MetadataId>,
    ): List<ReplaceableFile> {
        val withEpisode = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.METADATA_ID.`in`(titleIds))
        val links = db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.METADATA_ID.`in`(titleIds).or(MEDIA_LINK.ID.`in`(withEpisode)),
                MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO),
                MEDIA_LINK.EXTRA_TYPE.isNull,
                MEDIA_LINK.MISSING_SINCE.isNull,
                MEDIA_LINK.DIRECTORY_ID.`in`(select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.eq(libraryId))),
            ).awaitInto<MediaLink>()
        val ids = links.map { it.id }
        val releases = findAll(ids).associateBy { it.mediaLinkId }
        val others = db
            .select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, MEDIA_LINK_EPISODE.METADATA_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(ids))
            .awaitInto<EpisodeOfFile>()
            .groupBy({ it.mediaLinkId }, { it.metadataId })
        return links.map { ReplaceableFile(it, setOfNotNull(it.metadataId) + others[it.id].orEmpty(), releases[it.id]) }
    }

    private class EpisodeOfFile(
        val mediaLinkId: MediaLinkId,
        val metadataId: MetadataId,
    )
}
