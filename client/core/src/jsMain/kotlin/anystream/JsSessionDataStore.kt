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
package anystream

import anystream.client.SessionDataStore
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.window

internal class JsSessionDataStore : SessionDataStore {
    override fun write(
        key: String,
        value: String,
    ) {
        localStorage.setItem(key, value)
    }

    override fun read(key: String): String? {
        return localStorage.getItem(key)
    }

    override fun remove(key: String) {
        localStorage.removeItem(key)
    }

    override val isBrowser: Boolean get() = true

    /** Cookies without an end are shared by all tabs, and gone once the browser is closed. */
    override var openedBy: String?
        get() = document.cookie
            .split("; ")
            .firstOrNull { it.startsWith("$openedKey=") }
            ?.substringAfter('=')
        set(value) {
            if (value == openedBy) return
            val lifetime = if (value == null) "; Max-Age=0" else ""
            document.cookie = "$openedKey=${value.orEmpty()}; Path=/; SameSite=Strict$lifetime"
        }

    /** Cookies are shared between the ports of an address. */
    private val openedKey: String get() = "as-opened-${window.location.port}"
}
