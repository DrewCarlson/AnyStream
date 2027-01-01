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

/**
 * The bars of wide movies are often cut off, so either the width or the height is enough. An upright video counts like the
 * same picture on its side.
 */
enum class VideoResolution(
    val label: String,
    val minWidth: Int,
    val minHeight: Int,
) {
    UHD("4K", 3200, 1800),
    FULL_HD("1080p", 1600, 900),
    HD("720p", 1100, 650),
    SD("SD", 0, 0),
    ;

    companion object {
        fun of(
            width: Int,
            height: Int,
        ): VideoResolution = entries.first { maxOf(width, height) >= it.minWidth || minOf(width, height) >= it.minHeight }
    }
}
