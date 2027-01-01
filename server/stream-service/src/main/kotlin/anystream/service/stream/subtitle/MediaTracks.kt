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

import anystream.models.AudioTrack
import anystream.models.SubtitleTrack
import anystream.models.languageTag
import anystream.models.normalizeLanguage
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.Stream
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.inputStream
import kotlin.io.path.nameWithoutExtension

/** Followed by the id of the media link. */
internal const val EXTERNAL_PREFIX = "file-"
private const val EMBEDDED_PREFIX = "embedded-"

private val IMAGE_CODECS = setOf("hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub")
private val TEXT_CODECS = setOf("subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text", "subviewer", "microdvd")

private val TEXT_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa", "sub")

/** VobSub files share the extension of text formats, but contain pictures in an MPEG program stream. */
private val VOBSUB_HEADER = byteArrayOf(0, 0, 1, 0xBA.toByte())

/** Codes for content without a language or with several. */
private val NO_LANGUAGE = setOf("und", "mis", "mul", "zxx")

private val FORCED_WORDS = setOf("forced", "foreign")
private val PARTIAL_WORDS = setOf("signs", "songs")
private val FULL_WORDS = setOf("full", "dialogue", "dialog")
private const val COMMENTARY_WORD = "commentary"
private val AUDIO_DESCRIPTION_WORDS = setOf("descriptive", "description", "described")
private val HEARING_IMPAIRED_WORDS = setOf("sdh", "cc", "hi")
private val WORD_SEPARATOR = Regex("""[^\p{L}\p{N}]+""")

/** Tags like `pt-BR` and `zh-Hant-TW`, whose region would otherwise look like a language. */
private val REGIONAL_TAG = Regex("""(?<![\p{L}\p{N}])([a-z]{2,3})(?:[-_][a-z]{4})?[-_][a-z]{2}(?![\p{L}\p{N}])""")

/** They look like a language, but only tell where the one before is spoken or how it is written. */
private val REGION_WORDS = setOf("latin", "uk", "br", "ca", "ch", "tw")
private val AMERICA_WORDS = setOf("america", "american")

private val Stream.title: String? get() = getTag("title")

private val Stream.titleWords: List<String> get() = title.orEmpty().lowercase().split(WORD_SEPARATOR)

private val Stream.language: String?
    get() = getTag("language")?.let { normalizeLanguage(it) ?: languageTag(it) }?.takeUnless(NO_LANGUAGE::contains)

/** @param position among the audio tracks of the file. */
internal fun Stream.toAudioTrack(
    position: Int,
    codec: String,
): AudioTrack {
    val words = titleWords
    return AudioTrack(
        index = position,
        codec = codec,
        channels = channels,
        language = language,
        title = title,
        isDefault = disposition?.default == true,
        isCommentary = disposition?.comment == true || COMMENTARY_WORD in words,
        isAudioDescription = disposition?.visualImpaired == true || words.any(AUDIO_DESCRIPTION_WORDS::contains),
    )
}

/** The subtitles of a media file, without formats that can't be shown. */
internal fun findEmbeddedSubtitles(streams: List<Stream>): List<SubtitleTrack> {
    return streams
        .filter { it.codecType == StreamType.SUBTITLE && it.codecName in TEXT_CODECS + IMAGE_CODECS }
        .map { stream ->
            val words = stream.titleWords
            SubtitleTrack(
                id = "$EMBEDDED_PREFIX${stream.index}",
                codec = stream.codecName,
                language = stream.language,
                title = stream.title,
                isDefault = stream.disposition?.default == true,
                isForced = stream.disposition?.forced == true || words.areForced(),
                isHearingImpaired = stream.disposition?.hearingImpaired == true || words.any(HEARING_IMPAIRED_WORDS::contains),
                isCommentary = stream.disposition?.comment == true || COMMENTARY_WORD in words,
                isImage = stream.codecName in IMAGE_CODECS,
            )
        }
}

/** The index of the stream in the media file, or null when the track is in its own file. */
internal fun SubtitleTrack.streamIndex(): Int? = id.removePrefix(EMBEDDED_PREFIX).takeIf { it != id }?.toIntOrNull()

/** Read language and purpose from names like `Movie.en.forced.srt` or `2_English.srt`, null when [file] isn't text. */
internal fun describeSubtitleFile(
    id: String,
    file: Path,
    videoStem: String,
): SubtitleTrack? {
    val extension = file.extension.lowercase()
    if (extension !in TEXT_EXTENSIONS || (extension == "sub" && !file.isTextSub())) return null
    val stem = file.nameWithoutExtension
    // The name of the video can contain words that look like a language.
    val name = if (stem.startsWith(videoStem, ignoreCase = true)) stem.drop(videoStem.length) else stem
    val description = name.lowercase()
    val words = description.split(WORD_SEPARATOR).filter(String::isNotEmpty)
    val qualifiers = HEARING_IMPAIRED_WORDS + FORCED_WORDS + PARTIAL_WORDS + FULL_WORDS + COMMENTARY_WORD + "default"
    // "hi" is Hindi when there is no other language.
    val languageWords = description
        .replace(REGIONAL_TAG) { tag -> tag.groupValues[1].takeIf { normalizeLanguage(it) != null } ?: tag.value }
        .split(WORD_SEPARATOR)
        .filterNot { it.isEmpty() || it in qualifiers || it in AMERICA_WORDS }
        .takeLast(2)
        .filter { normalizeLanguage(it) != null }
    val languageWord = languageWords.lastOrNull { it !in REGION_WORDS } ?: languageWords.lastOrNull()
    val language = languageWord?.let(::normalizeLanguage) ?: "hin".takeIf { "hi" in words }
    val hasRegion = languageWord != languageWords.lastOrNull() || REGIONAL_TAG.containsMatchIn(description)
    return SubtitleTrack(
        id = id,
        codec = if (extension == "srt") "subrip" else extension,
        language = language,
        // Otherwise there would be nothing to recognize it by.
        title = if (language == null) stem else name.trim { !it.isLetterOrDigit() && it != ')' }.takeIf { hasRegion },
        isDefault = "default" in words,
        isForced = words.areForced(),
        isHearingImpaired = words.any { it in HEARING_IMPAIRED_WORDS && !(it == "hi" && language == "hin") },
        isCommentary = COMMENTARY_WORD in words,
        isExternal = true,
    )
}

/**
 * Whether [subtitle] belongs to [video], and not to another file of the same title.
 *
 * @param otherVideos of the title.
 */
internal fun belongsTo(
    subtitle: Path,
    video: Path,
    otherVideos: List<Path>,
): Boolean {
    if (!subtitle.startsWith(video.parent)) return false

    fun matchLength(file: Path) =
        file.nameWithoutExtension.takeIf { subtitle.nameWithoutExtension.startsWith(it, ignoreCase = true) }?.length ?: 0
    val neighbors = otherVideos.filter { it != video && subtitle.startsWith(it.parent) }
    val length = matchLength(video)
    // The name tells more than the folder, which only decides between equal names, so that two videos can't rule out each other.
    return neighbors.none { other ->
        val otherLength = matchLength(other)
        otherLength > length || (otherLength == length && other.parent.nameCount > video.parent.nameCount)
    }
}

private fun List<String>.areForced(): Boolean = any(FORCED_WORDS::contains) || (any(PARTIAL_WORDS::contains) && none(FULL_WORDS::contains))

private fun Path.isTextSub(): Boolean =
    runCatching { inputStream().use { it.readNBytes(VOBSUB_HEADER.size) } }
        .map { !it.contentEquals(VOBSUB_HEADER) }
        .getOrDefault(false)
