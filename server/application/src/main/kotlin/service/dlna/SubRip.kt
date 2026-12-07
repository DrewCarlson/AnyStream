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
package anystream.service.dlna

import anystream.models.SubtitleCue
import kotlin.time.Duration

private val OTHER_TAG = Regex("""<(?!/?[ibu]>)[^<>]*>""")

/** The text has the markup of WebVTT, of which SubRip only knows some tags. */
internal fun List<SubtitleCue>.toSubRip(): String =
    withIndex().joinToString("") { (index, cue) ->
        val text = cue.text
            .replace(OTHER_TAG, "")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
        "${index + 1}\r\n${cue.start.toSubRipTime()} --> ${cue.end.toSubRipTime()}\r\n$text\r\n\r\n"
    }

private fun Duration.toSubRipTime(): String = toDidlTime().replace('.', ',').padStart("00:00:00,000".length, '0')
