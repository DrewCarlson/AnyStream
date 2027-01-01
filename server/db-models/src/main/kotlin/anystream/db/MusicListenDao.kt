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
import anystream.db.tables.references.MUSIC_LISTEN
import anystream.db.util.awaitFirstOrNull
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicTrack
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.OrderField
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.`val`
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val SHELF_SIZE = 20
private val TOP_PERIOD = 90.days

private const val MIX_SIZE = 50

/** A mix is chosen from the tracks of so many albums, which is enough for some variety. */
private const val MIX_ALBUMS = 100
private const val MIX_OWN_ALBUMS = 20

/** The tracks that users have listened to, and what follows from that. Nobody else can see them. */
@SingleIn(ServerScope::class)
@Inject
class MusicListenDao(
    private val db: DSLContext,
    private val musicDao: MusicDao,
) {
    /** @return the id of the new listen, null when the file has no track anymore. */
    suspend fun insert(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        startedAt: Instant,
        listened: Duration,
        device: String? = null,
        client: String? = null,
    ): Int? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val id = tx
                .insertInto(
                    MUSIC_LISTEN,
                    MUSIC_LISTEN.USER_ID,
                    MUSIC_LISTEN.METADATA_ID,
                    MUSIC_LISTEN.STARTED_AT,
                    MUSIC_LISTEN.LISTENED_MS,
                    MUSIC_LISTEN.DEVICE,
                    MUSIC_LISTEN.CLIENT,
                ).select(
                    select(
                        `val`(userId, MUSIC_LISTEN.USER_ID),
                        METADATA.ID,
                        `val`(startedAt, MUSIC_LISTEN.STARTED_AT),
                        `val`(listened.inWholeMilliseconds, MUSIC_LISTEN.LISTENED_MS),
                        `val`(device, MUSIC_LISTEN.DEVICE),
                        `val`(client, MUSIC_LISTEN.CLIENT),
                    ).from(MEDIA_LINK)
                        .join(METADATA)
                        .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
                        .where(MEDIA_LINK.ID.eq(mediaLinkId), METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_TRACK)),
                ).returningResult(MUSIC_LISTEN.ID)
                .awaitFirstOrNull()
                ?.value1()
            if (id != null) tx.queueListen(userId, mediaLinkId, startedAt)
            id
        }

    /** Does nothing when the user has deleted it. */
    suspend fun update(
        id: Int,
        listened: Duration,
    ) {
        db
            .update(MUSIC_LISTEN)
            .set(MUSIC_LISTEN.LISTENED_MS, listened.inWholeMilliseconds)
            .where(MUSIC_LISTEN.ID.eq(id))
            .awaitFirstOrNull()
    }

    /** Also what still has to be sent to other services. */
    suspend fun deleteAll(userId: UserId) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(MUSIC_LISTEN).where(MUSIC_LISTEN.USER_ID.eq(userId)).awaitFirstOrNull()
            tx.removeQueuedListens(userId)
        }
    }

    /** @param libraryId null for all libraries. */
    suspend fun find(
        userId: UserId,
        libraryId: LibraryId?,
        access: ContentAccess,
        now: Instant = Clock.System.now(),
    ): MusicListensResponse {
        val isVisible = METADATA.PARENT_ID.`in`(playableTitleIds(access, libraryId))
        val isOwn = MUSIC_LISTEN.USER_ID.eq(userId).and(isVisible)
        val isTop = isOwn.and(MUSIC_LISTEN.STARTED_AT.ge(now - TOP_PERIOD))
        val lastHeardAt = max(MUSIC_LISTEN.STARTED_AT)
        val mostHeard = listOf(count().desc(), lastHeardAt.desc())
        return MusicListensResponse(
            recentAlbums = musicDao.findAlbumsById(findIds(METADATA.PARENT_ID, isOwn, listOf(lastHeardAt.desc()))),
            topAlbums = musicDao.findAlbumsById(findIds(METADATA.PARENT_ID, isTop, mostHeard)),
            topTracks = musicDao.findTracksById(findIds(METADATA.ID, isTop, mostHeard), access),
        )
    }

    /** What the user played last, in all libraries. */
    suspend fun findRecentAlbums(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<MusicAlbum> {
        val isOwn = MUSIC_LISTEN.USER_ID.eq(userId).and(METADATA.PARENT_ID.`in`(playableTitleIds(access, libraryId = null)))
        return musicDao.findAlbumsById(findIds(METADATA.PARENT_ID, isOwn, listOf(max(MUSIC_LISTEN.STARTED_AT).desc()), limit))
    }

    private suspend fun findIds(
        id: Field<MetadataId?>,
        condition: Condition,
        order: List<OrderField<*>>,
        limit: Int = SHELF_SIZE,
    ): List<MetadataId> =
        db
            .select(id)
            .from(MUSIC_LISTEN)
            .join(METADATA)
            .on(METADATA.ID.eq(MUSIC_LISTEN.METADATA_ID))
            .where(condition)
            .groupBy(id)
            .orderBy(order)
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it.value1()!! }

    /**
     * Tracks that fit to the artist, album or track [from]: by the same artist or with the same genres when there are
     * enough of them. Empty when the user can't see [from].
     */
    suspend fun findMix(
        from: MetadataId,
        userId: UserId,
        access: ContentAccess,
        now: Instant = Clock.System.now(),
        random: Random = Random,
    ): List<MusicTrack> {
        val seeds = musicDao.findTracksOf(from, access)
        if (seeds.isEmpty()) return emptyList()
        val seedAlbumIds = seeds.map(MusicTrack::albumId).toSet()
        val artistIds = findAlbumArtists(access)
        val seedArtistIds = seedAlbumIds.mapNotNull(artistIds::get).toSet()
        val relatedIds = findAlbumsWithGenresOf(seedAlbumIds)
        val (own, others) = artistIds.keys.shuffled(random).partition { artistIds[it] in seedArtistIds }
        val albumIds = (own.sortedByDescending { it in seedAlbumIds }.take(MIX_OWN_ALBUMS) + others.sortedByDescending { it in relatedIds })
            .take(MIX_ALBUMS)
        val heardAt = findLastHeard(userId, albumIds)

        fun candidate(track: MusicTrack): MixCandidate? {
            val artistId = artistIds[track.albumId] ?: return null
            return MixCandidate(track, artistId, artistId in seedArtistIds, track.albumId in relatedIds, heardAt[track.id])
        }
        val first = candidate(seeds.random(random)) ?: return emptyList()
        val candidates = musicDao.findTracksOfAlbums(albumIds, access).filter { it.id != first.track.id }.mapNotNull(::candidate)
        return createMix(first, candidates, MIX_SIZE, now, random)
    }

    /** The artists of all albums that can be played. */
    private suspend fun findAlbumArtists(access: ContentAccess): Map<MetadataId, MetadataId> =
        db
            .select(METADATA.ID, METADATA.PARENT_ID)
            .from(METADATA)
            .where(
                METADATA.MEDIA_TYPE.eq(MediaType.MUSIC_ALBUM),
                METADATA.PARENT_ID.isNotNull,
                METADATA.ID.`in`(playableTitleIds(access)),
            ).orderBy(METADATA.ID)
            .fetchAsync()
            .await()
            .associate { (albumId, artistId) -> albumId!! to artistId!! }

    private suspend fun findAlbumsWithGenresOf(albumIds: Set<MetadataId>): Set<MetadataId> {
        val own = METADATA_GENRE.`as`("own_genre")
        return db
            .selectDistinct(METADATA_GENRE.METADATA_ID)
            .from(METADATA_GENRE)
            .where(METADATA_GENRE.GENRE_ID.`in`(select(own.GENRE_ID).from(own).where(own.METADATA_ID.`in`(albumIds))))
            .fetchAsync()
            .await()
            .mapTo(mutableSetOf()) { it.value1()!! }
    }

    private suspend fun findLastHeard(
        userId: UserId,
        albumIds: List<MetadataId>,
    ): Map<MetadataId, Instant> =
        db
            .select(MUSIC_LISTEN.METADATA_ID, max(MUSIC_LISTEN.STARTED_AT))
            .from(MUSIC_LISTEN)
            .join(METADATA)
            .on(METADATA.ID.eq(MUSIC_LISTEN.METADATA_ID))
            .where(MUSIC_LISTEN.USER_ID.eq(userId), METADATA.PARENT_ID.`in`(albumIds))
            .groupBy(MUSIC_LISTEN.METADATA_ID)
            .fetchAsync()
            .await()
            .associate { (trackId, heardAt) -> trackId!! to heardAt!! }
}
