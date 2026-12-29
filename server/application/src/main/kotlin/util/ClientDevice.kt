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
package anystream.util

import anystream.models.api.CLIENT_HEADER
import anystream.models.api.DEVICE_HEADER
import io.ktor.http.HttpHeaders
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header

private const val MAX_NAME_LENGTH = 64

/** They change how the rest is shown, or break the line. */
private val HIDDEN_CHARACTERS = setOf(CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)

/** The order matters, as browsers also name those they are compatible with. */
private val BROWSERS = listOf(
    "Edg" to "Edge",
    "OPR/" to "Opera",
    "SamsungBrowser/" to "Samsung Internet",
    "Firefox/" to "Firefox",
    "FxiOS/" to "Firefox",
    "Chrome/" to "Chrome",
    "CriOS/" to "Chrome",
    "Safari/" to "Safari",
)
private val SYSTEMS = listOf(
    "Windows" to "Windows",
    "Android" to "Android",
    "iPhone" to "iPhone",
    "iPad" to "iPad",
    "CrOS" to "ChromeOS",
    "Mac OS X" to "macOS",
    "Linux" to "Linux",
)

/** What a device tells about itself, so its user recognizes it. */
data class ClientDevice(
    val name: String?,
    val client: String?,
)

/** Apps send headers, browsers are recognized by their user agent. Null for older apps. */
fun ApplicationCall.clientDevice(): ClientDevice? {
    val name = request.header(DEVICE_HEADER)?.let(::cleanName)
    val client = request.header(CLIENT_HEADER)?.let(::cleanName)
    if (name != null || client != null) return ClientDevice(name, client)
    return request.header(HttpHeaders.UserAgent)?.let(::describeBrowser)?.let { ClientDevice(it, "Web") }
}

private fun cleanName(header: String): String? {
    val name = try {
        header.decodeURLPart()
    } catch (_: URLDecodeException) {
        header
    }
    return name
        .filterNot { it.isISOControl() || it.category in HIDDEN_CHARACTERS }
        .trim()
        .take(MAX_NAME_LENGTH)
        .ifEmpty { null }
}

internal fun describeBrowser(userAgent: String): String? {
    if (!userAgent.startsWith("Mozilla/")) return null
    val browser = BROWSERS.firstOrNull { (token) -> token in userAgent }?.second
    val system = SYSTEMS.firstOrNull { (token) -> token in userAgent }?.second
    return if (browser != null && system != null) "$browser on $system" else browser ?: system
}
