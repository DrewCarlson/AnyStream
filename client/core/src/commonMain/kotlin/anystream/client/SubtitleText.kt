/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.client

import anystream.models.SubtitleCue

/** A part of a cue with the same style. */
data class SubtitleSpan(
    val text: String,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderlined: Boolean = false,
)

private val TAG = Regex("<(/?)([^<>. ]*)(?:[. ][^<>]*)?>")

private val ENTITIES = mapOf(
    "&lt;" to "<",
    "&gt;" to ">",
    "&nbsp;" to "\u00A0",
    "&lrm;" to "\u200E",
    "&rlm;" to "\u200F",
    // Last, or it would create the others.
    "&amp;" to "&",
)

/** Read the WebVTT markup, tags that have no style are dropped. */
fun SubtitleCue.toSpans(): List<SubtitleSpan> {
    val styles = mutableSetOf<String>()
    val spans = mutableListOf<SubtitleSpan>()

    fun append(markup: String) {
        if (markup.isEmpty()) return
        val content = ENTITIES.entries.fold(markup) { result, (entity, character) -> result.replace(entity, character) }
        spans += SubtitleSpan(content, isBold = "b" in styles, isItalic = "i" in styles, isUnderlined = "u" in styles)
    }

    var position = 0
    TAG.findAll(text).forEach { tag ->
        append(text.substring(position, tag.range.first))
        val (slash, name) = tag.destructured
        if (slash.isEmpty()) styles += name else styles -= name
        position = tag.range.last + 1
    }
    append(text.substring(position))
    return spans
}

/** Whether the cue avoids something at the bottom of the picture. */
val SubtitleCue.isAtTop: Boolean
    get() {
        val line = settings
            .split(' ')
            .firstOrNull { it.startsWith("line:") }
            ?.substring("line:".length)
            ?.substringBefore(',')
            ?: return false
        return if (line.endsWith('%')) {
            (line.dropLast(1).toDoubleOrNull() ?: 100.0) < 50
        } else {
            // Lines are counted from the top, and from the bottom when they are negative.
            line.toIntOrNull() in 0..5
        }
    }
