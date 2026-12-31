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

/** An audio track of a media file, [index] is its position among the audio tracks. */
@Serializable
data class AudioTrack(
    val index: Int,
    val codec: String,
    val channels: Int? = null,
    val language: String? = null,
    val title: String? = null,
    val isDefault: Boolean = false,
    val isCommentary: Boolean = false,
    /** Describes what is shown, for people who can't see the picture. */
    val isAudioDescription: Boolean = false,
) {
    val label: String
        get() {
            val name = trackName(
                language = language,
                title = title,
                details = listOfNotNull(
                    "Commentary".takeIf { isCommentary },
                    "Audio description".takeIf { isAudioDescription },
                ),
            )
            // Titles often contain the format.
            val format = listOfNotNull(channelLayout(channels), CODEC_NAMES[codec])
                .filterNot { name.contains(it, ignoreCase = true) }
            return if (format.isEmpty()) name else "$name · ${format.joinToString(" ")}"
        }
}

/** A subtitle inside a media file or in a file next to it. */
@Serializable
data class SubtitleTrack(
    val id: String,
    val codec: String,
    val language: String? = null,
    val title: String? = null,
    val isDefault: Boolean = false,
    /** Only covers foreign dialogue and signs. */
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val isCommentary: Boolean = false,
    val isExternal: Boolean = false,
    /** Pictures can't be converted to text, only drawn into the video or by players that support them. */
    val isImage: Boolean = false,
    /** Where a player gets the [SubtitleCues], null for pictures. */
    val url: String? = null,
) {
    val label: String
        get() = trackName(
            language = language,
            title = title,
            details = listOfNotNull(
                "Forced".takeIf { isForced },
                "SDH".takeIf { isHearingImpaired },
                "Commentary".takeIf { isCommentary },
                "External".takeIf { isExternal },
            ),
        )
}

@Serializable
enum class SubtitleMode {
    OFF,

    /** Only forced subtitles in the language of the audio. */
    FORCED,

    /** Full subtitles when the audio isn't in a preferred language, else like [FORCED]. */
    FOREIGN_AUDIO,

    ALWAYS,
}

/** In [TrackPreferences.audioLanguages], for the language that a title was made in. */
const val ORIGINAL_LANGUAGE = "original"

/** Languages are ISO 639 codes, the first is preferred most. */
@Serializable
data class TrackPreferences(
    /** Can also have [ORIGINAL_LANGUAGE]. */
    val audioLanguages: List<String> = emptyList(),
    val subtitleLanguages: List<String> = emptyList(),
    val subtitleMode: SubtitleMode = SubtitleMode.FORCED,
    val prefersHearingImpaired: Boolean = false,
)

private const val UNKNOWN_LANGUAGE = "Unknown"

private val CODEC_NAMES = mapOf(
    "aac" to "AAC",
    "ac3" to "Dolby Digital",
    "eac3" to "Dolby Digital Plus",
    "eac3_joc" to "Dolby Atmos",
    "truehd" to "Dolby TrueHD",
    "dts" to "DTS",
    "flac" to "FLAC",
    "alac" to "ALAC",
    "mp3" to "MP3",
    "opus" to "Opus",
    "vorbis" to "Vorbis",
    "pcm" to "PCM",
)

/** Like "Dolby Digital Plus 5.1". */
fun audioFormatLabel(
    codec: String,
    channels: Int?,
): String = listOfNotNull(CODEC_NAMES[codec] ?: codec.uppercase(), channelLayout(channels)).joinToString(" ")

private fun channelLayout(channels: Int?): String? =
    when (channels) {
        null, 0 -> null
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        7 -> "6.1"
        8 -> "7.1"
        else -> "$channels channels"
    }

/** Starts with the language, [details] are only added when [title] doesn't mention them. */
private fun trackName(
    language: String?,
    title: String?,
    details: List<String>,
): String {
    val languageName = knownLanguageName(language)
    val extra = title?.trim()?.takeUnless { it.isEmpty() || details.any { detail -> detail.equals(it, ignoreCase = true) } }
    val name = when {
        languageName == null -> extra ?: UNKNOWN_LANGUAGE
        extra == null -> languageName
        extra.startsWith(languageName, ignoreCase = true) -> extra
        else -> "$languageName - $extra"
    }
    val missing = details.filterNot { name.contains(it, ignoreCase = true) }
    return if (missing.isEmpty()) name else "$name (${missing.joinToString()})"
}

fun languageName(code: String?): String = knownLanguageName(code) ?: UNKNOWN_LANGUAGE

private fun knownLanguageName(code: String?): String? = findLanguage(code)?.name?.substringBefore(',')

/** ISO 639-2/T codes and names, sorted by name. */
val KNOWN_LANGUAGES: Map<String, String> by lazy {
    IsoLanguageCodes.codes
        .map { it.iso639_2T to it.name.substringBefore(',') }
        .sortedBy { (_, name) -> name }
        .toMap()
}

/** The same with ISO 639-1 codes, without those that have none. */
val LANGUAGES_WITH_SHORT_CODE: Map<String, String> by lazy {
    IsoLanguageCodes.codes
        .mapNotNull { language -> language.iso639_1.ifEmpty { null }?.let { it to language.name.substringBefore(',') } }
        .sortedBy { (_, name) -> name }
        .toMap()
}

/** The two written forms of Norwegian, `nor` can be either of them. */
private val NORWEGIAN_FORMS = setOf("nob", "nno")

/** Compares ISO 639-1, 639-2/T and 639-2/B codes, ignoring regions like in `pt-BR`. */
fun isSameLanguage(
    a: String?,
    b: String?,
): Boolean {
    val first = findLanguage(a)?.iso639_2T ?: a
    val second = findLanguage(b)?.iso639_2T ?: b
    return when {
        first.isNullOrBlank() -> false
        first == "nor" && second in NORWEGIAN_FORMS -> true
        second == "nor" && first in NORWEGIAN_FORMS -> true
        else -> first.equals(second, ignoreCase = true)
    }
}

/** The ISO 639-2/T code for a code or an English language name. */
fun normalizeLanguage(value: String?): String? = (findLanguage(value) ?: IsoLanguageCodes.byName(value.orEmpty()))?.iso639_2T

/** A tag for players, which expect the shortest code. Null when [code] isn't a language code. */
fun languageTag(code: String?): String? =
    findLanguage(code)?.iso639_1 ?: code?.substringBefore('-')?.lowercase()?.takeIf { tag -> tag.length == 3 && tag.all { it in 'a'..'z' } }

private fun findLanguage(code: String?): LangCode? {
    val primary = code?.substringBefore('-')?.substringBefore('_').orEmpty()
    return when (primary.length) {
        2 -> IsoLanguageCodes.by639_1(primary)
        3 -> IsoLanguageCodes.by639_2(primary)
        else -> null
    }
}

/** The track that matches one of another file best, null when none has the same language and purpose. */
fun findSimilarAudio(
    tracks: List<AudioTrack>,
    other: AudioTrack,
): AudioTrack? {
    return tracks
        .filter {
            matchesLanguage(it.language, other.language) &&
                it.isCommentary == other.isCommentary &&
                it.isAudioDescription == other.isAudioDescription
        }.minWithOrNull(
            compareBy<AudioTrack> { it.title != other.title }
                .thenBy { it.channels != other.channels }
                .thenBy { it.index != other.index }
                .thenBy { !it.isDefault },
        )
}

/** Like [findSimilarAudio], text is preferred. */
fun findSimilarSubtitle(
    tracks: List<SubtitleTrack>,
    other: SubtitleTrack,
): SubtitleTrack? {
    return tracks
        .filter {
            matchesLanguage(it.language, other.language) &&
                it.isForced == other.isForced &&
                it.isCommentary == other.isCommentary
        }.minWithOrNull(
            compareBy<SubtitleTrack> { it.isImage }
                .thenBy { it.isHearingImpaired != other.isHearingImpaired }
                .thenBy { it.title != other.title }
                .thenBy { it.isExternal != other.isExternal }
                .thenBy { it.id != other.id },
        )
}

private fun matchesLanguage(
    first: String?,
    second: String?,
): Boolean = if (first == null || second == null) first == second else isSameLanguage(first, second)
