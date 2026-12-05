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
package anystream.data

import anystream.db.MediaLinkDao
import anystream.db.isPresent
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import org.jooq.impl.DSL.select

private const val CHUNK_SIZE = 500

/** Finds the files to prepare versions of. Of titles with several files, it's the one that [userId][UserId] would play. */
@SingleIn(ServerScope::class)
@Inject
class PreparedFileQueries(
    private val db: DSLContext,
    private val mediaLinkDao: MediaLinkDao,
    private val mediaStateQueries: UserMediaStateQueries,
) {
    /** For a movie, an episode or everything of a season or show. Null for an id that the user doesn't know. */
    suspend fun findOfTitle(
        metadataId: MetadataId,
        access: ContentAccess,
        userId: UserId,
    ): List<MediaLinkId>? =
        mediaStateQueries
            .findTitles(metadataId, access, includeSpecials = true)
            ?.let { findFiles(it.ids, access, userId) }

    /** For everything in a library that the user hasn't watched. */
    suspend fun findUnwatched(
        libraryId: LibraryId,
        access: ContentAccess,
        userId: UserId,
    ): List<MediaLinkId> {
        val files = select(MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(DIRECTORY.LIBRARY_ID.eq(libraryId), MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO), isPresent())
        val titles = select(MEDIA_LINK.METADATA_ID)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.`in`(files), MEDIA_LINK.METADATA_ID.isNotNull)
            .union(
                select(MEDIA_LINK_EPISODE.METADATA_ID)
                    .from(MEDIA_LINK_EPISODE)
                    .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(files)),
            )
        val ids = db
            .select(METADATA.ID)
            .from(METADATA)
            .where(
                METADATA.ID.`in`(titles),
                METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_EPISODE),
                isMarked(userId, METADATA.ID).not(),
            ).orderBy(METADATA.ROOT_ID, METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.TITLE)
            .awaitInto<MetadataId>()
        return findFiles(ids, access, userId)
    }

    private suspend fun findFiles(
        titleIds: List<MetadataId>,
        access: ContentAccess,
        userId: UserId,
    ): List<MediaLinkId> =
        titleIds
            .chunked(CHUNK_SIZE)
            .flatMap { ids ->
                val files = mediaLinkDao
                    .findFilesToPlay(ids, access, userId)
                    .filter { it.descriptor == Descriptor.VIDEO && it.type == MediaLinkType.LOCAL }
                    .groupBy(MediaLink::metadataId)
                ids.mapNotNull { files[it]?.first()?.id }
            }.distinct()
}
