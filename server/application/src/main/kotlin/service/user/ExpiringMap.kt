/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.user

import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal class ExpiringMap<T : Any>(
    private val timeout: Duration,
    private val timeSource: TimeSource,
) {
    private class Entry<T>(
        val value: T,
        val expiresAt: TimeMark,
    )

    private val entries = ConcurrentHashMap<String, Entry<T>>()

    operator fun get(key: String): T? = entries[key]?.unexpired()

    fun put(
        key: String,
        value: T,
        timeout: Duration = this.timeout,
    ) {
        entries.values.removeIf { it.expiresAt.hasPassedNow() }
        entries[key] = Entry(value, timeSource.markNow() + timeout)
    }

    fun remove(key: String): T? = entries.remove(key)?.unexpired()

    private fun Entry<T>.unexpired(): T? = value.takeUnless { expiresAt.hasPassedNow() }
}
