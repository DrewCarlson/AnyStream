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

import anystream.data.hasFile
import anystream.data.isRegularEpisode
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.PlaylistEpisode
import anystream.models.api.PlaylistItem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record7
import org.jooq.ResultQuery
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

private val SHOW = METADATA.`as`("show")

/** Movies and episodes that users play in an order of their own. */
@SingleIn(ServerScope::class)
@Inject
class PlaylistDao(
    db: DSLContext,
) : UserPlaylists(db, UserListKind.VIDEO) {
    /** Titles stay in the list while their files are missing. */
    override fun isShown(access: ContentAccess): Condition = access.allowsTitle()

    /** The titles in their order, without the files to play. */
    suspend fun findItems(
        playlistId: UserListId,
        access: ContentAccess,
    ): List<PlaylistItem> =
        selectItems()
            .join(USER_LIST_ITEM)
            .on(USER_LIST_ITEM.METADATA_ID.eq(METADATA.ID))
            .where(USER_LIST_ITEM.LIST_ID.eq(playlistId), access.allowsTitle())
            .orderBy(USER_LIST_ITEM.POSITION)
            .awaitItems()

    /** Like a playlist to which [titleIds] were added, movies and shows. */
    internal suspend fun findItemsOf(
        titleIds: List<MetadataId>,
        access: ContentAccess,
    ): List<PlaylistItem> {
        if (titleIds.isEmpty()) return emptyList()
        // SQLite reads every episode when both are searched at once.
        val movies = selectItems()
            .where(METADATA.ID.`in`(titleIds), METADATA.MEDIA_TYPE.eq(MediaType.MOVIE), access.allowsTitle())
            .awaitItems()
        val episodes = selectItems()
            .where(METADATA.ROOT_ID.`in`(titleIds), METADATA.isRegularEpisode(), hasFile(METADATA.ID, access))
            .orderBy(METADATA.PARENT_INDEX, METADATA.INDEX)
            .awaitItems()
        val items = (movies + episodes).groupBy { it.episode?.showId ?: it.metadataId }
        return titleIds.flatMap { items[it].orEmpty() }
    }

    private fun selectItems() =
        db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                METADATA.FIRST_AVAILABLE_AT,
                METADATA.PARENT_INDEX,
                METADATA.INDEX,
                SHOW.ID,
                SHOW.TITLE,
            ).from(METADATA)
            .leftJoin(SHOW)
            .on(SHOW.ID.eq(METADATA.ROOT_ID))

    private suspend fun ResultQuery<
        Record7<MetadataId?, String?, Instant?, Int?, Int?, MetadataId?, String?>,
    >.awaitItems(): List<PlaylistItem> =
        fetchAsync()
            .await()
            .map { (id, title, releasedAt, seasonNumber, number, showId, showTitle) ->
                PlaylistItem(
                    metadataId = id!!,
                    title = title.orEmpty(),
                    episode = showId?.let { PlaylistEpisode(it, showTitle.orEmpty(), seasonNumber ?: 0, number ?: 0) },
                    year = releasedAt?.toLocalDateTime(TimeZone.UTC)?.year,
                )
            }

    /**
     * Adds a movie or episode to the end, or the episodes of a season or show that have a file. Shows come without
     * their specials.
     *
     * @return how many of them are new, null if the user doesn't know the title or playlist.
     */
    suspend fun add(
        userId: UserId,
        playlistId: UserListId,
        metadataId: MetadataId,
        access: ContentAccess,
    ): Int? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (!tx.isOwner(userId, playlistId)) return@transactionCoroutine null
            val type = tx
                .select(METADATA.MEDIA_TYPE)
                .from(METADATA)
                .where(METADATA.ID.eq(metadataId), access.allowsTitle())
                .awaitInto<MediaType>()
                .singleOrNull()
            val titles = when (type) {
                null -> return@transactionCoroutine null

                MediaType.TV_SHOW -> METADATA.ROOT_ID.eq(metadataId).and(METADATA.isRegularEpisode())

                MediaType.TV_SEASON -> METADATA.PARENT_ID.eq(metadataId).and(METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))

                MediaType.MOVIE, MediaType.TV_EPISODE -> null

                // Players of videos can't continue with them.
                MediaType.MUSIC_ARTIST,
                MediaType.MUSIC_ALBUM,
                MediaType.MUSIC_TRACK,
                MediaType.AUDIOBOOK,
                MediaType.BOOK,
                -> return@transactionCoroutine null
            }
            val ids = if (titles == null) {
                listOf(metadataId)
            } else {
                tx
                    .select(METADATA.ID)
                    .from(METADATA)
                    .where(titles, hasFile(METADATA.ID, access))
                    .orderBy(METADATA.PARENT_INDEX, METADATA.INDEX)
                    .awaitInto<MetadataId>()
            }
            tx.appendToList(playlistId, ids)
        }
}
