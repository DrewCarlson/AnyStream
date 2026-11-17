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

import anystream.db.tables.references.USER_TITLE_TRACKS
import anystream.db.tables.references.USER_TRACK_PREFERENCES
import anystream.di.ServerScope
import anystream.json
import anystream.models.MetadataId
import anystream.models.TrackPreferences
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.SerializationException
import org.jooq.DSLContext
import org.slf4j.LoggerFactory

/** Which audio and subtitles users want, in general and for single titles. Both are stored as JSON. */
@SingleIn(ServerScope::class)
@Inject
class TrackPreferencesDao(
    private val db: DSLContext,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun find(userId: UserId): TrackPreferences {
        return db
            .select(USER_TRACK_PREFERENCES.PREFERENCES)
            .from(USER_TRACK_PREFERENCES)
            .where(USER_TRACK_PREFERENCES.USER_ID.eq(userId))
            .awaitFirstOrNull()
            ?.value1()
            ?.let { decode<TrackPreferences>(it) }
            ?: TrackPreferences()
    }

    suspend fun save(
        userId: UserId,
        preferences: TrackPreferences,
    ) {
        val value = json.encodeToString(preferences)
        db
            .insertInto(USER_TRACK_PREFERENCES)
            .set(USER_TRACK_PREFERENCES.USER_ID, userId)
            .set(USER_TRACK_PREFERENCES.PREFERENCES, value)
            .onConflict(USER_TRACK_PREFERENCES.USER_ID)
            .doUpdate()
            .set(USER_TRACK_PREFERENCES.PREFERENCES, value)
            .awaitFirstOrNull()
    }

    /** @param titleId of a movie or show. */
    suspend fun findTitleTracks(
        userId: UserId,
        titleId: MetadataId,
    ): TitleTracks {
        return db
            .select(USER_TITLE_TRACKS.TRACKS)
            .from(USER_TITLE_TRACKS)
            .where(USER_TITLE_TRACKS.USER_ID.eq(userId), USER_TITLE_TRACKS.METADATA_ID.eq(titleId))
            .awaitFirstOrNull()
            ?.value1()
            ?.let { decode<TitleTracks>(it) }
            ?: TitleTracks()
    }

    suspend fun saveTitleTracks(
        userId: UserId,
        titleId: MetadataId,
        tracks: TitleTracks,
    ) {
        val value = json.encodeToString(tracks)
        db
            .insertInto(USER_TITLE_TRACKS)
            .set(USER_TITLE_TRACKS.USER_ID, userId)
            .set(USER_TITLE_TRACKS.METADATA_ID, titleId)
            .set(USER_TITLE_TRACKS.TRACKS, value)
            .onConflict(USER_TITLE_TRACKS.USER_ID, USER_TITLE_TRACKS.METADATA_ID)
            .doUpdate()
            .set(USER_TITLE_TRACKS.TRACKS, value)
            .awaitFirstOrNull()
    }

    private inline fun <reified T> decode(value: String): T? =
        try {
            json.decodeFromString<T>(value)
        } catch (e: SerializationException) {
            logger.warn("Ignoring unreadable {}", T::class.simpleName, e)
            null
        }
}
