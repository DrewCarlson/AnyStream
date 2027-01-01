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
import kotlinx.browser.window
import org.w3c.dom.HTMLAnchorElement
import org.w3c.dom.url.URL
import org.w3c.files.Blob

/** Lets the browser download the address by itself. The page stays open, as the server answers with an attachment. */
internal fun openDownload(url: String) {
    val link = document.createElement("a") as HTMLAnchorElement
    link.href = url
    link.download = ""
    link.click()
}

/** Lets the browser store it like any other download. */
internal fun saveFile(
    content: Blob,
    name: String,
) {
    val url = URL.createObjectURL(content)
    val link = document.createElement("a") as HTMLAnchorElement
    link.href = url
    link.download = name
    link.click()
    // Some browsers read it later.
    window.setTimeout({ URL.revokeObjectURL(url) }, 60_000)
}
