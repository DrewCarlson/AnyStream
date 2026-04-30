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

import kotlinx.serialization.Serializable

@Serializable
enum class ImageType {
    POSTER,
    BACKDROP,
    BANNER,
    LOGO,
    THUMB,
    ART,
    CLEARLOGO,
    PROFILE,
    ;

    companion object {
        /**
         * Map a legacy lowercase string literal (e.g. `"poster"`, `"backdrop"`)
         * onto an [ImageType]. Returns `null` for unrecognised input.
         *
         * Used by the metadata-image migration step to upgrade existing rows
         * that stored image type as a free-form string.
         */
        fun fromLegacyString(s: String): ImageType? {
            return when (s.trim().lowercase()) {
                "poster" -> POSTER
                "backdrop" -> BACKDROP
                "banner" -> BANNER
                "logo" -> LOGO
                "thumb", "thumbnail" -> THUMB
                "art", "fanart" -> ART
                "clearlogo" -> CLEARLOGO
                "profile" -> PROFILE
                else -> null
            }
        }
    }
}
