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
package anystream.util

import anystream.models.UserId
import kotlinx.browser.localStorage

/** Whether the menu had the own requests of [userId] the last time, for as long as the server doesn't answer. */
internal class RequestsMemory(
    userId: UserId?,
) {
    private val key = "requests-${userId?.value}"

    var isShown: Boolean
        get() = localStorage.getItem(key) != null
        set(value) = if (value) localStorage.setItem(key, "true") else localStorage.removeItem(key)
}
