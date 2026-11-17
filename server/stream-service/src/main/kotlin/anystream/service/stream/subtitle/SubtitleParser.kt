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
package anystream.service.stream.subtitle

import anystream.models.SubtitleCue
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val TIME = """(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})"""
private val TIME_VALUE = Regex(TIME)
private val TIMING_LINE = Regex("""^\s*$TIME\s*-->\s*$TIME(.*)$""")
private val CUE_NUMBER = Regex("""^\s*\d+\s*$""")

// Damaged files can open many tags without closing them, so a tag can't contain the start of another one.
private val OVERRIDE_BLOCK = Regex("""\{\\[^{}]*}""")
private val TOP_ALIGNMENT = Regex("""\\a(?:n[789]|[567](?!\d))""")
private val ASS_BLOCK = Regex("""\{[^{}]*}""")
private val ASS_STYLE = Regex("""\\(?:([ibup])(\d+)|r)""")
private val ASS_LINE_BREAK = Regex("""\\[Nn]""")
private val ASS_FIELDS = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
private val FONT_TAG = Regex("""</?font[^<>]*>""", RegexOption.IGNORE_CASE)
private val STYLE_TAG = Regex("""</?[ibu]>""", RegexOption.IGNORE_CASE)
private val BLANK_LINES = Regex("""\n\s*\n""")

/** Longer ones are not meant to be read, for example when the file is damaged. */
private const val MAX_CUE_LENGTH = 5_000

/** How many more characters than errors a file needs to be UTF-8 with some damage. */
private const val UTF8_CONFIDENCE = 4

/** Tolerates missing cue numbers, blank lines inside of cues, and tags of other subtitle formats. */
internal fun parseSubRip(content: String): List<SubtitleCue> {
    val lines = content.toLines()
    val timings = lines.indices.mapNotNull { index -> TIMING_LINE.find(lines[index])?.let { index to it } }
    return timings
        .mapIndexedNotNull { position, (line, timing) ->
            val next = timings.getOrNull(position + 1)?.first
            val textLines = lines.subList(line + 1, next ?: lines.size).toMutableList()
            if (next != null && textLines.lastOrNull()?.matches(CUE_NUMBER) == true) textLines.removeLast()
            val text = textLines.joinToString("\n")
            createCue(
                timing = timing,
                text = text.subRipToWebVtt(),
                settings = text.alignmentSettings(),
            )
        }.sortedBy(SubtitleCue::start)
}

/** Styles, regions and comments are dropped. */
internal fun parseWebVtt(content: String): List<SubtitleCue> {
    val lines = content.toLines()
    return lines.indices
        .mapNotNull { index ->
            val timing = TIMING_LINE.find(lines[index]) ?: return@mapNotNull null
            createCue(
                timing = timing,
                text = lines
                    .subList(index + 1, lines.size)
                    .asSequence()
                    .takeWhile { it.isNotBlank() && "-->" !in it }
                    .joinToString("\n"),
                settings = timing.groupValues.last().trim(),
            )
        }.sortedBy(SubtitleCue::start)
}

/** Reads SSA too. Positions, colors and drawings are dropped. */
internal fun parseAss(content: String): List<SubtitleCue> {
    var fields = ASS_FIELDS
    return content
        .toLines()
        .mapNotNull { line ->
            if (line.startsWith("Format:")) fields = line.substringAfter(':').split(',').map { it.trim().lowercase() }
            if (!line.startsWith("Dialogue:")) return@mapNotNull null
            val values = fields.zip(line.substringAfter(':').split(',', limit = fields.size)).toMap()
            val start = values["start"]?.let { TIME_VALUE.matchEntire(it.trim()) } ?: return@mapNotNull null
            val end = values["end"]?.let { TIME_VALUE.matchEntire(it.trim()) } ?: return@mapNotNull null
            val text = values["text"].orEmpty()
            createCue(
                start = parseTime(start.groupValues.drop(1)),
                end = parseTime(end.groupValues.drop(1)),
                text = assToWebVtt(text),
                settings = text.alignmentSettings(),
            )
        }.sortedBy(SubtitleCue::start)
        .joinRepeated()
}

/** Signs are often made of several layers, or of one event for each frame. */
private fun List<SubtitleCue>.joinRepeated(): List<SubtitleCue> {
    val cues = mutableListOf<SubtitleCue>()
    val lastIndex = mutableMapOf<Pair<String, String>, Int>()
    forEach { cue ->
        val key = cue.text to cue.settings
        val index = lastIndex[key]
        if (index != null && cue.start <= cues[index].end) {
            cues[index] = cues[index].copy(end = maxOf(cues[index].end, cue.end))
        } else {
            lastIndex[key] = cues.size
            cues += cue
        }
    }
    return cues
}

/** Decode the bytes of a subtitle file, older ones often use the legacy charset of their language. */
internal fun decodeSubtitle(
    bytes: ByteArray,
    language: String? = null,
): String {
    val (charset, bomSize) = when {
        bytes.startsWith(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
        bytes.startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
        bytes.startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
        else -> null to 0
    }
    if (charset != null) return String(bytes, bomSize, bytes.size - bomSize, charset)
    return try {
        Charsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        val content = String(bytes, Charsets.UTF_8)
        val errors = content.count { it == '\uFFFD' }
        val isDamaged = content.count { it > '\u007F' } - errors > errors * UTF8_CONFIDENCE
        if (isDamaged) content else String(bytes, legacyCharset(language))
    }
}

/** @param language an ISO 639-2/T code. */
private fun legacyCharset(language: String?): Charset {
    val name = when (language) {
        "ces", "slk", "pol", "hun", "hrv", "slv", "ron", "bos", "sqi" -> "windows-1250"
        "rus", "ukr", "bul", "srp", "mkd", "bel" -> "windows-1251"
        "ell" -> "windows-1253"
        "tur" -> "windows-1254"
        "heb" -> "windows-1255"
        "ara", "fas" -> "windows-1256"
        "est", "lav", "lit" -> "windows-1257"
        "vie" -> "windows-1258"
        "tha" -> "x-windows-874"
        "jpn" -> "windows-31j"
        "kor" -> "x-windows-949"
        "zho" -> "GB18030"
        else -> "windows-1252"
    }
    return if (Charset.isSupported(name)) Charset.forName(name) else Charsets.ISO_8859_1
}

private fun createCue(
    timing: MatchResult,
    text: String,
    settings: String,
): SubtitleCue? {
    val values = timing.groupValues
    return createCue(parseTime(values.subList(1, 5)), parseTime(values.subList(5, 9)), text, settings)
}

private fun createCue(
    start: Duration,
    end: Duration,
    text: String,
    settings: String,
): SubtitleCue? {
    val cleanText = text.trim().replace(BLANK_LINES, "\n")
    return if (end <= start || cleanText.length !in 1..MAX_CUE_LENGTH) null else SubtitleCue(start, end, cleanText, settings)
}

private fun parseTime(parts: List<String>): Duration {
    val (hours, minutes, seconds, fraction) = parts
    return (hours.toIntOrNull() ?: 0).hours +
        minutes.toInt().minutes +
        seconds.toInt().seconds +
        fraction.padEnd(3, '0').toInt().milliseconds
}

private fun String.subRipToWebVtt(): String {
    val text = replace(OVERRIDE_BLOCK, "").replace(FONT_TAG, "")
    var position = 0
    return buildString {
        STYLE_TAG.findAll(text).forEach { tag ->
            append(text.substring(position, tag.range.first).escape())
            append(tag.value.lowercase())
            position = tag.range.last + 1
        }
        append(text.substring(position).escape())
    }
}

private fun assToWebVtt(content: String): String {
    val styles = sortedSetOf<String>()
    var isDrawing = false
    var position = 0
    return buildString {
        fun appendText(end: Int) {
            if (isDrawing) return
            val text = content.substring(position, end).replace(ASS_LINE_BREAK, "\n").replace("\\h", " ")
            // Tags around nothing would hide blank lines.
            val tags = if (text.isBlank()) emptyList() else styles.toList()
            tags.forEach { append("<$it>") }
            append(text.escape())
            tags.asReversed().forEach { append("</$it>") }
        }
        ASS_BLOCK.findAll(content).forEach { block ->
            appendText(block.range.first)
            ASS_STYLE.findAll(block.value).forEach { style ->
                val (name, value) = style.destructured
                val isOn = value.any { it != '0' }
                when {
                    name.isEmpty() -> styles.clear()
                    name == "p" -> isDrawing = isOn
                    isOn -> styles.add(name)
                    else -> styles.remove(name)
                }
            }
            position = block.range.last + 1
        }
        appendText(content.length)
    }
}

private fun String.alignmentSettings(): String =
    if (ASS_BLOCK.findAll(this).any {
            TOP_ALIGNMENT.containsMatchIn(it.value)
        }
    ) {
        "line:0"
    } else {
        ""
    }

private fun String.escape(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun String.toLines(): List<String> = removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')

private fun ByteArray.startsWith(vararg prefix: Int): Boolean =
    size >= prefix.size && prefix.indices.all { this[it] == prefix[it].toByte() }
