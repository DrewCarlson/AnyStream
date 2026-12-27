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
package anystream.acquisition.download

import java.io.IOException
import java.nio.channels.UnresolvedAddressException

private const val MAX_LENGTH = 500
private const val MIN_SECRET_LENGTH = 4
private val ADDRESS = Regex("""\b(?:[a-z][a-z0-9+.-]*://|magnet:\?)\S+""", RegexOption.IGNORE_CASE)
private val LAST_ADDRESS = Regex("""\s+[-–]\s+${ADDRESS.pattern}$""", RegexOption.IGNORE_CASE)
private val TAG = Regex("<[^>]*>")

/** Texts of a client can have the address of a release with the key of a user, or the client's own [secret]. */
internal fun cleanClientText(
    text: String,
    secret: String?,
): String {
    val withoutSecret = if (secret != null && secret.length >= MIN_SECRET_LENGTH) text.replace(secret, "***") else text
    return withoutSecret
        .replace(TAG, " ")
        .trim()
        .replace(LAST_ADDRESS, "")
        .replace(ADDRESS, "***")
        .take(MAX_LENGTH)
}

/** Whether nothing answered, as opposed to an answer that can't be read. */
internal fun Throwable.isConnectionError(): Boolean =
    generateSequence(this) { it.cause.takeIf { cause -> cause !== it } }
        .take(5)
        .any { it is IOException || it is UnresolvedAddressException }

/** Below a [folder] of the client, with the slashes that it uses. */
internal fun joinClientPath(
    folder: String,
    path: String,
): String {
    val separator = if ('\\' in folder && '/' !in folder) '\\' else '/'
    return folder.trimEnd('/', '\\') + separator + path
}

internal fun isAbsoluteClientPath(path: String): Boolean =
    path.startsWith("/") || path.startsWith("\\\\") || (path.getOrNull(1) == ':' && path.getOrNull(2).let { it == '\\' || it == '/' })
