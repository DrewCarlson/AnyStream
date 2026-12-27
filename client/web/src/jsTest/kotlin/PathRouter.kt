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
package anystream

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import app.softwork.routingcompose.Path
import app.softwork.routingcompose.Router
import kotlinx.browser.window

/** Really opens pages, without the address bar. */
internal class PathRouter(
    path: String,
) : Router {
    private val address = mutableStateOf(path)

    val path: String get() = address.value
    val opened = mutableListOf<String>()

    override val currentPath get() = Path(path.substringBefore('?'), null)

    override fun navigate(
        to: String,
        hide: Boolean,
        replace: Boolean,
    ) {
        opened += to
        address.value = to.substringBefore('#')
    }

    @Composable
    override fun getPath(initPath: String): State<String> = address
}

/** A window with this width until [restore], for what asks for it by itself. */
internal class WindowWidth(
    width: Int,
) {
    private val original = js("Object").getOwnPropertyDescriptor(window, "innerWidth")

    init {
        change(width)
    }

    fun change(width: Int) {
        val value = js("({ configurable: true, writable: true })")
        value.value = width
        js("Object").defineProperty(window, "innerWidth", value)
    }

    fun restore() {
        js("Object").defineProperty(window, "innerWidth", original)
    }
}
