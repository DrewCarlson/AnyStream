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
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.TAG
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TagId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.select

data class MusicGenre(
    val id: TagId,
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
)

/** All of the music that a user can play, for programs that copy the whole catalog. */
@SingleIn(ServerScope::class)
@Inject
class MusicCatalogDao(
    private val db: DSLContext,
) {
    /** Always in the same order. */
    suspend fun findTrackIds(
        access: ContentAccess,
        limit: Int,
        offset: Int,
    ): List<MetadataId> =
        db
            .selectDistinct(METADATA.ID)
            .from(METADATA)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.METADATA_ID.eq(METADATA.ID))
            .where(METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_TRACK), isPlayable(access, libraryId = null))
            .orderBy(METADATA.ID)
            .limit(limit)
            .offset(offset)
            .awaitInto()

    /** The genres of all albums by their names, with the tracks that [findTrackIds] finds. */
    suspend fun findGenres(access: ContentAccess): List<MusicGenre> {
        val track = METADATA.`as`("track")
        val playable = select(MEDIA_LINK.METADATA_ID).from(MEDIA_LINK).where(isPlayable(access, libraryId = null))
        return db
            .select(TAG.ID, TAG.NAME, countDistinct(METADATA.ID), countDistinct(track.ID))
            .from(METADATA)
            .join(METADATA_GENRE)
            .on(METADATA_GENRE.METADATA_ID.eq(METADATA.ID))
            .join(TAG)
            .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
            .leftJoin(track)
            .on(track.PARENT_ID.eq(METADATA.ID), track.ID.`in`(playable))
            .where(METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ALBUM), METADATA.ID.`in`(playableTitleIds(access)))
            .groupBy(TAG.ID)
            .orderBy(lower(TAG.NAME))
            .fetchAsync()
            .await()
            .map { (id, name, albums, tracks) -> MusicGenre(id!!, name!!, albums, tracks) }
    }
}
