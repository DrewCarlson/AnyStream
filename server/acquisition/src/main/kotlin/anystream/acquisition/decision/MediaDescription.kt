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
package anystream.acquisition.decision

import anystream.acquisition.release.AudioCodec
import anystream.acquisition.release.AudioFormat
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.VideoCodec

private const val UHD_HEIGHT = 2160

/** More of them don't fit next to a release. */
private const val LANGUAGES_SHOWN = 2

/** What people see of a release or file, in short words that are the same in all languages. */
internal class MediaDescription(
    private val facts: MediaFacts,
    private val originalLanguage: String?,
    private val serverLanguage: String,
) {
    /** Like "French + English + 2". Null when nothing is known. */
    val languages: String? = describeLanguages()

    /** What sets it apart from others in a list, like "1080p WEB", "HEVC" and "Atmos 5.1". */
    fun findLabels(): List<String> = describe().map { it.second }

    /** The same with what each of them is about. The names are stored, see [anystream.acquisition.search.GroupStatistics]. */
    fun describe(): List<Pair<String, String>> =
        listOf(
            "picture" to describePicture(),
            "languages" to languages,
            "codec" to facts.videoCodec?.toText(),
            "hdr" to describeHdr(),
            "sound" to describeSound(),
        ).mapNotNull { (kind, label) -> label?.let { kind to it } }

    private fun describeLanguages(): String? {
        val spoken = facts.languages
        val codes = spoken.codes.sortedWith(compareBy({ it != originalLanguage }, { it != serverLanguage }, { it }))
        val names = codes.map(::nameLanguage) + listOfNotNull("Original".takeIf { spoken.hasOriginal && originalLanguage == null })
        val others = (names.size - LANGUAGES_SHOWN).takeIf { it > 0 }?.toString()
            ?: "more".takeIf { !spoken.isComplete && names.isNotEmpty() }
        return (names.take(LANGUAGES_SHOWN) + listOfNotNull(others)).joinToString(" + ").ifEmpty { null }
    }

    private fun describePicture(): String? {
        val quality = facts.quality
        val modifier = quality.toText()?.takeIf { quality.modifier != QualityModifier.NONE }?.substringAfterLast(' ')
        return listOfNotNull(
            quality.resolution?.let { if (it.height == UHD_HEIGHT) "4K" else "${it.height}p" },
            if (quality.source in WEB_SOURCES) "WEB" else quality.source?.toText(),
            modifier,
        ).joinToString(" ").ifEmpty { null }
    }

    private fun describeHdr(): String? =
        when {
            HdrKind.DOLBY_VISION in facts.hdr -> "Dolby Vision"
            HdrKind.HDR10_PLUS in facts.hdr -> "HDR10+"
            HdrKind.HDR10 in facts.hdr -> "HDR10"
            HdrKind.HLG in facts.hdr -> "HLG"
            else -> null
        }

    /** The usual formats are only named when nothing else is known. */
    private fun describeSound(): String? {
        val best = facts.audio.maxWithOrNull(compareBy<AudioFormat> { it.channelCount ?: 0 }.thenBy { it.isAtmos }) ?: return null
        val isUsual = best.codec in SMALL_CODECS && best.channels != null
        val name = if (best.isAtmos) "Atmos" else best.codec?.takeUnless { isUsual }?.toText()
        return listOfNotNull(name, best.channels).joinToString(" ").ifEmpty { null }
    }
}

/** See [MediaDescription.findLabels]. */
internal fun describe(
    subject: PreferenceSubject,
    serverLanguage: String = DEFAULT_SERVER_LANGUAGE,
): List<String> = MediaDescription(MediaFacts(subject, serverLanguage), subject.originalLanguage, serverLanguage).findLabels()

/** Without the one for the bass. */
internal val AudioFormat.channelCount: Int? get() = channels?.substringBefore('.')?.toIntOrNull()

internal fun VideoCodec.toText(): String =
    when (this) {
        VideoCodec.MPEG2 -> "MPEG-2"
        VideoCodec.MPEG4 -> "MPEG-4"
        VideoCodec.VC1 -> "VC-1"
        VideoCodec.H264 -> "H.264"
        VideoCodec.H265 -> "HEVC"
        VideoCodec.VP9 -> "VP9"
        VideoCodec.AV1 -> "AV1"
    }

private fun AudioCodec.toText(): String =
    when (this) {
        AudioCodec.MP3 -> "MP3"
        AudioCodec.AAC -> "AAC"
        AudioCodec.VORBIS -> "Vorbis"
        AudioCodec.OPUS -> "Opus"
        AudioCodec.AC3 -> "Dolby Digital"
        AudioCodec.EAC3 -> "Dolby Digital Plus"
        AudioCodec.DTS, AudioCodec.DTS_ES -> "DTS"
        AudioCodec.DTS_HD -> "DTS-HD"
        AudioCodec.DTS_HD_MA -> "DTS-HD MA"
        AudioCodec.DTS_X -> "DTS:X"
        AudioCodec.TRUEHD -> "TrueHD"
        AudioCodec.FLAC -> "FLAC"
        AudioCodec.PCM -> "PCM"
    }
