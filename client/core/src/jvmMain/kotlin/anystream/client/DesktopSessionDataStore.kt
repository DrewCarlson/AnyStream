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
package anystream.client

import java.util.prefs.Preferences

// Note: All keys are lowercased for Windows registry storage
internal class DesktopSessionDataStore(
    private val prefs: Preferences = Preferences.userRoot().node("anystream.client"),
) : SessionDataStore {
    /** The length of a value is limited, so longer ones are continued under the next of these keys. */
    private fun keysOf(key: String): Sequence<String> {
        val firstKey = key.lowercase()
        return generateSequence(0) { it + 1 }.map { if (it == 0) firstKey else "$firstKey#$it" }
    }

    override fun write(
        key: String,
        value: String,
    ) {
        val parts = value.chunked(Preferences.MAX_VALUE_LENGTH).ifEmpty { listOf("") }
        keysOf(key).zip(parts.asSequence()).forEach { (partKey, part) -> prefs.put(partKey, part) }
        removeParts(key, first = parts.size)
    }

    override fun read(key: String): String? {
        val parts = keysOf(key).map { prefs.get(it, null) }.takeWhile { it != null }.toList()
        return if (parts.isEmpty()) null else parts.joinToString("")
    }

    override fun remove(key: String) = removeParts(key, first = 0)

    private fun removeParts(
        key: String,
        first: Int,
    ) {
        keysOf(key).drop(first).takeWhile { prefs.get(it, null) != null }.forEach(prefs::remove)
    }
}
