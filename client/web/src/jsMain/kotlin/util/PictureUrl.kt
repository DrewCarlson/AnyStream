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

import kotlin.io.encoding.Base64

/** Shows an encoded picture as the source of an image. */
fun ByteArray.toImageUrl(): String = "data:${pictureType(this)};base64,${Base64.encode(this)}"

/** Older servers made WebP pictures for seeking, newer ones JPEG. */
private fun pictureType(bytes: ByteArray): String =
    when (bytes.firstOrNull()) {
        'R'.code.toByte() -> "image/webp"
        0x89.toByte() -> "image/png"
        else -> "image/jpeg"
    }
