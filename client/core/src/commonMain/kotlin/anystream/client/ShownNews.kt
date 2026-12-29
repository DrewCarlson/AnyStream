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
package anystream.client

import anystream.models.UserId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Instant

/** Which news of one kind this device has told each user, so that none is told twice. */
class ShownNews(
    private val dataStore: SessionDataStore,
    /** Tells the kinds apart. */
    private val key: String,
) {
    private val _writes = MutableStateFlow(0)

    /** Another number after each [write], as the system can tell news while the app is open but hidden. */
    val writes: StateFlow<Int> = _writes.asStateFlow()

    private fun keyOf(userId: UserId) = "${key}_${userId.value}"

    /** When the last one that was told happened. Null when this device has never looked at them. */
    fun read(userId: UserId): Instant? = dataStore.readJson<Instant>(keyOf(userId))

    fun write(
        userId: UserId,
        until: Instant,
    ) {
        dataStore.write(keyOf(userId), json.encodeToString(until))
        _writes.update { it + 1 }
    }
}
