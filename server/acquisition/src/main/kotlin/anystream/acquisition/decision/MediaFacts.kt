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

import anystream.acquisition.importing.findBitDepth
import anystream.acquisition.importing.mainVideo
import anystream.acquisition.importing.nameChannels
import anystream.acquisition.importing.nameSound
import anystream.acquisition.importing.resolution
import anystream.acquisition.importing.withMeasured
import anystream.acquisition.release.AudioCodec
import anystream.acquisition.release.AudioFormat
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleasePart
import anystream.acquisition.release.VideoCodec
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.isSameLanguage
import anystream.models.normalizeLanguage

private const val COMMENTARY = "commentary"

/** Codes of tracks that name no language. */
private val NO_LANGUAGES = setOf("und", "mis", "mul", "zxx")

private val VIDEO_CODECS = mapOf(
    "h264" to VideoCodec.H264,
    "hevc" to VideoCodec.H265,
    "av1" to VideoCodec.AV1,
    "vp9" to VideoCodec.VP9,
    "vc1" to VideoCodec.VC1,
    "mpeg2video" to VideoCodec.MPEG2,
    "mpeg4" to VideoCodec.MPEG4,
)
private val AUDIO_CODECS = mapOf(
    "AAC" to AudioCodec.AAC,
    "AC3" to AudioCodec.AC3,
    "EAC3" to AudioCodec.EAC3,
    "TrueHD" to AudioCodec.TRUEHD,
    "DTS" to AudioCodec.DTS,
    "DTS-HD MA" to AudioCodec.DTS_HD_MA,
    "DTS-HD HRA" to AudioCodec.DTS_HD,
    "FLAC" to AudioCodec.FLAC,
    "PCM" to AudioCodec.PCM,
    "MP3" to AudioCodec.MP3,
    "Opus" to AudioCodec.OPUS,
    "Vorbis" to AudioCodec.VORBIS,
)
private val ATMOS_CODECS = setOf(AudioCodec.EAC3, AudioCodec.TRUEHD)
private const val HDR10_TRANSFER = "smpte2084"
private const val HLG_TRANSFER = "arib-std-b67"
private const val HDR10_COLORS = "bt2020nc"
private val SDR_TRANSFERS = setOf("bt709", "smpte170m", "bt470m", "bt470bg", "bt2020-10")

/** The languages that can be heard, as far as somebody knows them. */
internal data class SpokenLanguages(
    /** ISO 639-2/T codes. */
    val codes: Set<String>,
    /** Whether the original one is there, also when nobody knows which one that is. */
    val hasOriginal: Boolean,
    /** Whether there can't be others. */
    val isComplete: Boolean,
) {
    fun has(code: String): Boolean = codes.any { isSameLanguage(it, code) }
}

/**
 * What a release or file has. What was measured in it counts, and the name says the rest. Null or empty is always what neither of
 * them tells.
 */
internal class MediaFacts(
    private val subject: PreferenceSubject,
    private val serverLanguage: String,
) {
    val name: ReleaseName get() = subject.release
    private val streams = subject.streams
    private val video = streams.mainVideo
    private val sounds = streams.filter { it.type == StreamEncodingType.AUDIO && !it.isCommentary }

    val quality: Quality = name.quality.withMeasured(streams.resolution)
    val videoCodec: VideoCodec? = video?.let { VIDEO_CODECS[it.codecName] } ?: name.videoCodec

    /** Empty for a picture without HDR, as names of all others say it. */
    val hdr: Set<HdrKind> = findHdr()

    /** Whether there can be more than in [hdr], as nobody has said that there isn't. */
    val isHdrIncomplete: Boolean = subject.isNameIncomplete && video?.colorTransfer !in SDR_TRANSFERS

    /** All kinds of HDR need 10. */
    val bitDepth: Int? = video?.pixFmt?.let(::findBitDepth) ?: name.bitDepth ?: if (hdr.isNotEmpty()) 10 else null

    /** One for each track that isn't a commentary. */
    val audio: List<AudioFormat> = sounds.map { it.toFormat() }.ifEmpty { name.audio }

    /** Whether there can be something better than in [audio]. Older versions of the tools don't tell all of it. */
    val isAudioIncomplete: Boolean = subject.isNameIncomplete && (sounds.isEmpty() || sounds.any { it.profile.isNullOrBlank() })

    val languages: SpokenLanguages = findMeasuredLanguages() ?: findStatedLanguages()

    /** Null when nobody knows which ones there are. */
    val subtitles: Set<String>? = if (streams.isEmpty()) {
        name.languages.subtitles.takeIf { it.isNotEmpty() }
    } else {
        streams.filter { it.type == StreamEncodingType.SUBTITLE && !it.isCommentary }.mapNotNullTo(mutableSetOf()) { it.knownLanguage }
    }

    private fun findHdr(): Set<HdrKind> {
        // Streams don't tell these two.
        val stated = name.hdr intersect setOf(HdrKind.DOLBY_VISION, HdrKind.HDR10_PLUS)
        return when (video?.colorTransfer) {
            HDR10_TRANSFER -> {
                // Without the usual colors, only devices with Dolby Vision show it right.
                val isOnlyDolbyVision = name.hdr == setOf(HdrKind.DOLBY_VISION) && video.colorSpace != HDR10_COLORS
                if (isOnlyDolbyVision) stated else stated + HdrKind.HDR10
            }

            HLG_TRANSFER -> {
                stated + HdrKind.HLG
            }

            in SDR_TRANSFERS -> {
                stated - HdrKind.HDR10_PLUS
            }

            else -> {
                name.hdr
            }
        }
    }

    private fun StreamEncoding.toFormat(): AudioFormat {
        val sound = nameSound(this)
        val codec = AUDIO_CODECS[sound.removeSuffix(" Atmos")]
        // Older versions of the tools don't tell it.
        val isStated = profile.isNullOrBlank() && codec in ATMOS_CODECS && name.audio.any { it.isAtmos }
        return AudioFormat(codec, nameChannels(this), isAtmos = sound.endsWith(" Atmos") || isStated)
    }

    private fun findMeasuredLanguages(): SpokenLanguages? {
        val measured = sounds.map { it.knownLanguage }
        val codes = measured.filterNotNull().toSet()
        if (codes.isEmpty()) return null
        val original = subject.originalLanguage
        return SpokenLanguages(
            codes = codes,
            hasOriginal = original != null && codes.any { isSameLanguage(it, original) },
            isComplete = null !in measured,
        )
    }

    private fun findStatedLanguages(): SpokenLanguages {
        val stated = name.languages
        // Dubbed, but nobody knows in which language.
        if (!stated.isStated && (subject.isNameIncomplete || ReleasePart.LANGUAGES in name.unclear)) {
            return SpokenLanguages(emptySet(), hasOriginal = false, isComplete = false)
        }
        val original = subject.originalLanguage
        val several = if (stated.hasSeveral && !stated.isDual) subject.multiLanguages else emptySet()
        val hasOriginal = stated.hasOriginal || !stated.isStated || (stated.hasSeveral && !stated.isDual)
        val known = LinkedHashSet(stated.audio + several)
        if (hasOriginal && original != null) known += original
        if (!stated.hasSeveral) return SpokenLanguages(known, hasOriginal || original in known, isComplete = !subject.isNameIncomplete)
        if (stated.isDual) for (code in listOfNotNull(original, serverLanguage)) if (known.size < 2) known += code
        return SpokenLanguages(known, hasOriginal || original in known, isComplete = known.size >= 2 && !subject.isNameIncomplete)
    }
}

private val StreamEncoding.isCommentary: Boolean get() = title.orEmpty().contains(COMMENTARY, ignoreCase = true)

private val StreamEncoding.knownLanguage: String? get() = normalizeLanguage(language)?.takeIf { it !in NO_LANGUAGES }
