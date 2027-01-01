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
import anystream.db.tables.references.SCROBBLE
import anystream.db.tables.references.SCROBBLE_ACCOUNT
import anystream.db.tables.references.SHOW_ORDER
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitFirstOrNull
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.ScrobbleService
import kotlinx.coroutines.future.await
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import kotlin.time.Duration
import kotlin.time.Instant

internal val scrobbleJson = Json { ignoreUnknownKeys = true }

/** What a service needs to find a title. */
@Serializable
sealed interface ScrobbleTitle {
    @Serializable
    @SerialName("movie")
    data class Movie(
        val title: String,
        val year: Int? = null,
        val tmdbId: Int? = null,
        val imdbId: String? = null,
    ) : ScrobbleTitle

    @Serializable
    @SerialName("episode")
    data class Episode(
        val show: Movie,
        val season: Int,
        val number: Int,
    ) : ScrobbleTitle

    @Serializable
    @SerialName("track")
    data class Track(
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String,
        val number: Int? = null,
        val duration: Duration? = null,
    ) : ScrobbleTitle
}

private suspend fun DSLContext.findServices(
    userId: UserId,
    isForMusic: Boolean,
): List<ScrobbleService> =
    select(SCROBBLE_ACCOUNT.SERVICE)
        .from(SCROBBLE_ACCOUNT)
        .where(SCROBBLE_ACCOUNT.USER_ID.eq(userId))
        .fetchAsync()
        .await()
        .mapNotNull { it.value1() }
        .filter { it.isForMusic == isForMusic }

/**
 * Has to be called before the titles are marked.
 *
 * @param ignoredSince leaves out titles that were watched after it, or ever when it is null.
 */
internal suspend fun DSLContext.queueWatched(
    userId: UserId,
    metadataIds: Collection<MetadataId>,
    watchedAt: Instant,
    ignoredSince: Instant?,
) {
    val services = findServices(userId, isForMusic = false)
    if (services.isEmpty()) return
    val show = METADATA.`as`("show")
    val known = select(WATCHED_MEDIA.METADATA_ID)
        .from(WATCHED_MEDIA)
        .where(
            WATCHED_MEDIA.USER_ID.eq(userId),
            if (ignoredSince == null) noCondition() else WATCHED_MEDIA.WATCHED_AT.gt(ignoredSince),
        )
    val titles = select(
        METADATA.ID,
        METADATA.MEDIA_TYPE,
        METADATA.TITLE,
        METADATA.FIRST_AVAILABLE_AT,
        METADATA.TMDB_ID,
        METADATA.IMDB_ID,
        METADATA.REMOTE_ID,
        METADATA.PARENT_INDEX,
        METADATA.INDEX,
        show.TITLE,
        show.FIRST_AVAILABLE_AT,
        show.TMDB_ID,
        show.IMDB_ID,
        SHOW_ORDER.APPLIED_ORDER,
    ).from(METADATA)
        .leftJoin(show)
        .on(show.ID.eq(METADATA.ROOT_ID))
        .leftJoin(SHOW_ORDER)
        .on(SHOW_ORDER.METADATA_ID.eq(METADATA.ROOT_ID))
        .where(METADATA.ID.`in`(metadataIds), METADATA.ID.notIn(known))
        .orderBy(METADATA.PARENT_INDEX, METADATA.INDEX)
        .fetchAsync()
        .await()
    titles.forEach { row ->
        val title = when (row.value2()) {
            MediaType.MOVIE -> {
                ScrobbleTitle.Movie(row.value3().orEmpty(), row.value4()?.year, row.value5(), row.value6())
            }

            MediaType.TV_EPISODE -> {
                val number = findDefaultNumber(row.value7(), row.value8(), row.value9(), order = row.value14()) ?: return@forEach
                val series = ScrobbleTitle.Movie(row.value10().orEmpty(), row.value11()?.year, row.value12(), row.value13())
                ScrobbleTitle.Episode(series, number.season, number.episode)
            }

            else -> {
                return@forEach
            }
        }
        queue(userId, services, row.value1()!!, title, watchedAt)
    }
}

/** Has to be called once for each time that the track is heard. */
internal suspend fun DSLContext.queueListen(
    userId: UserId,
    mediaLinkId: MediaLinkId,
    startedAt: Instant,
) {
    val services = findServices(userId, isForMusic = true)
    if (services.isEmpty()) return
    val album = METADATA.`as`("album")
    val albumArtist = METADATA.`as`("album_artist")
    val row = select(
        METADATA.ID,
        METADATA.TITLE,
        METADATA.ORIGINAL_TITLE,
        METADATA.INDEX,
        METADATA.RUNTIME,
        album.TITLE,
        albumArtist.TITLE,
    ).from(MEDIA_LINK)
        .join(METADATA)
        .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
        .join(album)
        .on(album.ID.eq(METADATA.PARENT_ID))
        .join(albumArtist)
        .on(albumArtist.ID.eq(album.PARENT_ID))
        .where(MEDIA_LINK.ID.eq(mediaLinkId))
        .awaitFirstOrNull() ?: return
    val artist = row.value7().orEmpty()
    val track = ScrobbleTitle.Track(
        title = row.value2().orEmpty(),
        artist = row.value3() ?: artist,
        album = row.value6().orEmpty(),
        albumArtist = artist,
        number = row.value4(),
        duration = row.value5(),
    )
    queue(userId, services, row.value1()!!, track, startedAt)
}

private suspend fun DSLContext.queue(
    userId: UserId,
    services: List<ScrobbleService>,
    metadataId: MetadataId,
    title: ScrobbleTitle,
    playedAt: Instant,
) {
    services.forEach { service ->
        insertInto(SCROBBLE)
            .set(SCROBBLE.USER_ID, userId)
            .set(SCROBBLE.SERVICE, service)
            .set(SCROBBLE.METADATA_ID, metadataId)
            .set(SCROBBLE.TITLE, scrobbleJson.encodeToString(title))
            .set(SCROBBLE.PLAYED_AT, playedAt)
            .awaitFirstOrNull()
    }
}

/** For titles that the user hasn't watched after all. */
internal suspend fun DSLContext.removeQueued(
    userId: UserId,
    metadataIds: Collection<MetadataId>,
) {
    deleteFrom(SCROBBLE)
        .where(SCROBBLE.USER_ID.eq(userId), SCROBBLE.METADATA_ID.`in`(metadataIds))
        .awaitFirstOrNull()
}

/** For a user who has cleared what was listened to. */
internal suspend fun DSLContext.removeQueuedListens(userId: UserId) {
    deleteFrom(SCROBBLE)
        .where(SCROBBLE.USER_ID.eq(userId), SCROBBLE.SERVICE.`in`(ScrobbleService.entries.filter { it.isForMusic }))
        .awaitFirstOrNull()
}

private val Instant.year: Int get() = toLocalDateTime(TimeZone.UTC).year
