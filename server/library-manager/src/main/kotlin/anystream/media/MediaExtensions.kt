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
package anystream.media

internal val VIDEO_EXTENSIONS = listOf(
    "webm",
    "mpg",
    "mp2",
    "mpeg",
    "mov",
    "mkv",
    "avi",
    "m4p",
    "mp4",
    "mts",
    "m2ts",
    "ts",
    "wmv",
    "mpe",
    "mpv",
    "m4v",
)

internal val AUDIO_EXTENSIONS = listOf(
    "3gp",
    "aac",
    "flac",
    "ogg",
    "mp3",
    "opus",
    "wav",
    "m4b",
    "oga",
    "tta",
    "m4a",
    "mka",
    "wma",
    "aif",
    "aiff",
    "ape",
    "wv",
)

internal val SUBTITLE_EXTENSIONS = listOf(
    "sub",
    "srt",
    "vtt",
    "ass",
    "ssa",
)

/** A CBR is only read when it is a ZIP archive, which many are. */
internal val BOOK_EXTENSIONS = listOf(
    "epub",
    "mobi",
    "azw3",
    "azw",
    "prc",
    "pdf",
    "cbz",
    "cbr",
)
