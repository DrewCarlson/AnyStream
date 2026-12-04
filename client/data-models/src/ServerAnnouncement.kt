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
package anystream.models

private const val MAX_NAME_BYTES = 63
private const val MAX_URL_LENGTH = 200

private val PUBLIC_URL_FORMAT = Regex("https?://([A-Za-z0-9.-]+|\\[[0-9a-fA-F:.]+\\])(:[0-9]{1,5})?(/[A-Za-z0-9._~-]+)*")

/** How servers describe themselves with DNS-SD, so that apps in the same network can list them. */
object ServerAnnouncement {
    const val SERVICE_TYPE = "_anystream._tcp"
    const val DEFAULT_NAME = "AnyStream"

    // The keys of the TXT record.
    const val ID = "id"
    const val NAME = "name"
    const val VERSION = "version"
    const val PATH = "path"
    const val PUBLIC_URL = "url"

    /** Makes a name that is safe to show, and short enough for the name of a service. */
    fun cleanName(text: String): String {
        var name = text
            .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
            .trim()
            .take(MAX_NAME_BYTES)
        while (name.encodeToByteArray().size > MAX_NAME_BYTES || name.lastOrNull()?.isHighSurrogate() == true) {
            name = name.dropLast(1)
        }
        return name.trim().ifEmpty { DEFAULT_NAME }
    }

    /** @return null for everything but a plain address, such as one with a password or a query. */
    fun cleanUrl(text: String?): String? =
        text
            ?.trim()
            ?.trimEnd('/')
            ?.takeIf { it.length <= MAX_URL_LENGTH && PUBLIC_URL_FORMAT.matches(it) }
}
