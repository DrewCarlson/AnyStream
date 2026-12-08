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

import anystream.db.tables.references.USER_MUSIC_PREFERENCES
import anystream.di.ServerScope
import anystream.json
import anystream.models.MusicPreferences
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.SerializationException
import org.jooq.DSLContext
import org.slf4j.LoggerFactory

/** How users want to hear music, stored as JSON. */
@SingleIn(ServerScope::class)
@Inject
class MusicPreferencesDao(
    private val db: DSLContext,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun find(userId: UserId): MusicPreferences {
        val value = db
            .select(USER_MUSIC_PREFERENCES.PREFERENCES)
            .from(USER_MUSIC_PREFERENCES)
            .where(USER_MUSIC_PREFERENCES.USER_ID.eq(userId))
            .awaitFirstOrNull()
            ?.value1() ?: return MusicPreferences()
        return try {
            json.decodeFromString(value)
        } catch (e: SerializationException) {
            logger.warn("Ignoring unreadable music preferences", e)
            MusicPreferences()
        }
    }

    suspend fun save(
        userId: UserId,
        preferences: MusicPreferences,
    ) {
        val value = json.encodeToString(preferences)
        db
            .insertInto(USER_MUSIC_PREFERENCES)
            .set(USER_MUSIC_PREFERENCES.USER_ID, userId)
            .set(USER_MUSIC_PREFERENCES.PREFERENCES, value)
            .onConflict(USER_MUSIC_PREFERENCES.USER_ID)
            .doUpdate()
            .set(USER_MUSIC_PREFERENCES.PREFERENCES, value)
            .awaitFirstOrNull()
    }
}
