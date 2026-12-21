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

import kotlinx.browser.document
import kotlin.properties.Delegates

private const val APP_TITLE = "AnyStream"

/** The title of the browser tab. What plays goes before the page that is open. */
internal object BrowserTitle {
    var page: String? by Delegates.observable(null) { _, _, _ -> show() }
    var playing: String? by Delegates.observable(null) { _, _, _ -> show() }

    private fun show() {
        document.title = listOfNotNull((playing ?: page)?.ifBlank { null }, APP_TITLE).joinToString(" · ")
    }
}
