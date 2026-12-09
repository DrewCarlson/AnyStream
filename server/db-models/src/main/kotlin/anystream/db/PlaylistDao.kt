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
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.models.api.PlaylistEpisode
import anystream.models.api.PlaylistItem
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record7
import org.jooq.ResultQuery
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.lower
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Instant

private val SHOW = METADATA.`as`("show")

/** Movies and episodes that users play in an order of their own. Everything is null or false for the playlist of another user. */
@SingleIn(ServerScope::class)
@Inject
class PlaylistDao(
    private val db: DSLContext,
) {
    /** By their names. */
    suspend fun findAll(
        userId: UserId,
        access: ContentAccess,
    ): List<Playlist> = findPlaylists(USER_LIST.USER_ID.eq(userId), access)

    suspend fun find(
        userId: UserId,
        playlistId: UserListId,
        access: ContentAccess,
    ): Playlist? = findPlaylists(isOwned(userId, playlistId), access).singleOrNull()

    private suspend fun findPlaylists(
        condition: Condition,
        access: ContentAccess,
    ): List<Playlist> =
        db
            .select(USER_LIST.ID, USER_LIST.NAME, count(METADATA.ID))
            .from(USER_LIST)
            .leftJoin(USER_LIST_ITEM)
            .on(USER_LIST_ITEM.LIST_ID.eq(USER_LIST.ID))
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(USER_LIST_ITEM.METADATA_ID), access.allowsTitle())
            .where(condition, USER_LIST.NAME.isNotNull)
            .groupBy(USER_LIST.ID)
            .orderBy(lower(USER_LIST.NAME), USER_LIST.ID)
            .fetchAsync()
            .await()
            .map { (id, name, size) -> Playlist(id!!, name!!, size) }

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

    suspend fun create(
        userId: UserId,
        name: String,
    ): Playlist {
        val id = UserListId(ObjectId.next())
        db
            .insertInto(USER_LIST)
            .set(USER_LIST.ID, id)
            .set(USER_LIST.USER_ID, userId)
            .set(USER_LIST.NAME, name)
            .set(USER_LIST.CREATED_AT, Clock.System.now())
            .awaitFirstOrNull()
        return Playlist(id, name, size = 0)
    }

    suspend fun rename(
        userId: UserId,
        playlistId: UserListId,
        name: String,
    ): Boolean =
        db
            .update(USER_LIST)
            .set(USER_LIST.NAME, name)
            .where(isOwned(userId, playlistId))
            .awaitFirstOrNull() == 1

    suspend fun delete(
        userId: UserId,
        playlistId: UserListId,
    ): Boolean =
        db
            .deleteFrom(USER_LIST)
            .where(isOwned(userId, playlistId))
            .awaitFirstOrNull() == 1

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

    suspend fun remove(
        userId: UserId,
        playlistId: UserListId,
        metadataId: MetadataId,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.isOwner(userId, playlistId) &&
                tx.deleteFrom(USER_LIST_ITEM).where(isItem(playlistId, metadataId)).awaitFirstOrNull() == 1
        }

    /**
     * Moves a title in front of [before], or to the end without it.
     *
     * @return whether both are in the playlist.
     */
    suspend fun move(
        userId: UserId,
        playlistId: UserListId,
        metadataId: MetadataId,
        before: MetadataId?,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()

            suspend fun findPosition(id: MetadataId) =
                tx
                    .select(USER_LIST_ITEM.POSITION)
                    .from(USER_LIST_ITEM)
                    .where(isItem(playlistId, id))
                    .awaitInto<Int>()
                    .singleOrNull()

            if (!tx.isOwner(userId, playlistId) || findPosition(metadataId) == null) return@transactionCoroutine false
            if (before == metadataId) return@transactionCoroutine true
            val position = if (before == null) {
                tx.findEndOfList(playlistId) + 1
            } else {
                val next = findPosition(before) ?: return@transactionCoroutine false
                tx
                    .update(USER_LIST_ITEM)
                    .set(USER_LIST_ITEM.POSITION, USER_LIST_ITEM.POSITION.plus(1))
                    .where(USER_LIST_ITEM.LIST_ID.eq(playlistId), USER_LIST_ITEM.POSITION.ge(next))
                    .awaitFirstOrNull()
                next
            }
            tx
                .update(USER_LIST_ITEM)
                .set(USER_LIST_ITEM.POSITION, position)
                .where(isItem(playlistId, metadataId))
                .awaitFirstOrNull()
            true
        }

    private suspend fun DSLContext.isOwner(
        userId: UserId,
        playlistId: UserListId,
    ): Boolean =
        select(USER_LIST.ID)
            .from(USER_LIST)
            .where(isOwned(userId, playlistId))
            .awaitInto<UserListId>()
            .isNotEmpty()

    /** The watchlist has no name and isn't changed here. */
    private fun isOwned(
        userId: UserId,
        playlistId: UserListId,
    ): Condition =
        USER_LIST.ID
            .eq(playlistId)
            .and(USER_LIST.USER_ID.eq(userId))
            .and(USER_LIST.NAME.isNotNull)

    private fun isItem(
        playlistId: UserListId,
        metadataId: MetadataId,
    ): Condition = USER_LIST_ITEM.LIST_ID.eq(playlistId).and(USER_LIST_ITEM.METADATA_ID.eq(metadataId))
}
