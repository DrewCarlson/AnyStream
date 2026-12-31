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
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.VideoCodec
import anystream.models.DownloadProtocol
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import anystream.models.isSameLanguage
import java.util.concurrent.ConcurrentHashMap

internal val SMALL_CODECS = setOf(AudioCodec.EAC3, AudioCodec.AC3, AudioCodec.AAC, AudioCodec.OPUS, AudioCodec.MP3, AudioCodec.VORBIS)
private val DTS_CODECS = setOf(AudioCodec.DTS, AudioCodec.DTS_ES, AudioCodec.DTS_HD)
internal val WEB_SOURCES = setOf(ReleaseSource.WEB_DL, ReleaseSource.WEB_RIP)
private val NO_WORD = Regex("[^\\p{L}\\p{N}]+")

/** Where 5.1 and 7.1 begin. */
private const val SURROUND_CHANNELS = 5
private const val LARGE_CHANNELS = 6

/** Whether something has the value of a choice. */
internal enum class Fit {
    YES,

    /** Together with something that says more about it, so [PolicyChoice.isNever] doesn't mean it. */
    ALSO,
    MAYBE,
    NO,
    ;

    val isCertain: Boolean get() = this == YES || this == ALSO
}

/** What is known about one item, and which of its choices that is. */
private class ItemReading(
    val value: String?,
    val fit: (PolicyChoice) -> Fit,
)

/** Compares one release or file with a policy. The only place that does it, for downloads, explanations and files. */
internal class PolicyReader(
    private val profile: QualityProfile,
    private val policy: ReleasePolicy,
    private val subject: PreferenceSubject,
) {
    private val facts = MediaFacts(subject, profile.serverLanguage)
    private val description = MediaDescription(facts, subject.originalLanguage, profile.serverLanguage)
    private val items = catalogOf(profile.serverLanguage)
    private val quality: Quality = facts.quality
    private val original: String? = subject.originalLanguage

    fun score(): PolicyScore =
        PolicyScore(policy.items.mapNotNull(::readPart), unusable = findUnusable(), hasOnlyForeignSubtitles = hasOnlyForeignSubtitles())

    /** Made for people who speak another language than those of the server, like VOSTFR for French ones. */
    private fun hasOnlyForeignSubtitles(): Boolean {
        // Then its points say it.
        if (policy.items.any { it.type == PolicyType.SUBTITLES && it.points > 0 && it.missing != null }) return false
        val subtitles = facts.subtitles.orEmpty()
        // Names that say nothing mostly mean English ones, so those can't be worse.
        val understood = listOf(profile.serverLanguage, DEFAULT_SERVER_LANGUAGE)
        return original != null && subtitles.isNotEmpty() && !facts.languages.has(profile.serverLanguage) &&
            subtitles.none { subtitle -> understood.any { isSameLanguage(subtitle, it) } }
    }

    /** Copies from cinemas and whole discs, whatever the policy says about the picture. */
    private fun findUnusable(): String? =
        when {
            facts.name.is3d -> "3D"
            quality.source?.isPreRelease == true -> quality.source.toText()
            quality.modifier == QualityModifier.DISC || quality.modifier == QualityModifier.RAW -> quality.toText()
            else -> null
        }

    /** Null for one that doesn't count here. */
    private fun readPart(item: PolicyItem): PolicyPart? {
        val info = items.find(item.type)?.takeIf { item.choices.isNotEmpty() } ?: return null
        if (item.missing == null || (info.isForShows && !subject.isShow)) return null
        if (item.type in PolicyType.OF_DOWNLOADS && subject.source == null) return null
        val reading = read(item) ?: return null
        val (never, allowed) = item.choices.partition { it.isNever }
        val fits = allowed.map(reading.fit)
        val place = fits.indexOfFirst { it.isCertain }.takeIf { it >= 0 }
        val possiblePlace = fits.indexOfFirst { it != Fit.NO }.takeIf { it >= 0 }
        val unwanted = never.firstOrNull { choice -> reading.fit(choice).let { it == Fit.YES || (it == Fit.ALSO && place == null) } }
        val isOnlyFirst = item.missing == PolicyMissing.REFUSE && allowed.isNotEmpty() && item.points > 0
        val isWithoutOthers = item.type in PolicyType.WITHOUT_OTHERS && allowed.isNotEmpty() && item.points > 0
        val isRefused = unwanted != null || (isOnlyFirst && possiblePlace != 0) || (isWithoutOthers && possiblePlace == null)
        val choice = place?.let(allowed::get) ?: unwanted
        return PolicyPart(
            item = item,
            name = info.name,
            value = if (choice != null && item.type in NAMED_BY_CHOICE) items.nameChoice(item.type, choice.value) else reading.value,
            place = place,
            possiblePlace = possiblePlace,
            // What isn't in a list of texts comes after the last one, which would be worth nothing otherwise.
            steps = if (item.type in PolicyType.OF_TEXTS && allowed.size > 1) allowed.size else allowed.size - 1,
            isRefused = isRefused,
            isUnsure = !isRefused &&
                (never.any { reading.fit(it) == Fit.MAYBE } || (isOnlyFirst && place != 0) || (isWithoutOthers && place == null)),
        )
    }

    private fun read(item: PolicyItem): ItemReading? =
        when (item.type) {
            PolicyType.PICTURE -> readPicture(item)

            PolicyType.LANGUAGE -> readLanguage(item)

            PolicyType.GROUP_BEFORE -> readGroupBefore()

            PolicyType.GROUP -> readGroup()

            PolicyType.CODEC -> readCodec()

            PolicyType.HDR -> readHdr()

            PolicyType.SPEAKERS -> readSpeakers()

            PolicyType.AUDIO -> readAudio()

            PolicyType.EXTRA_LANGUAGES -> readExtraLanguages()

            PolicyType.SIZE -> readSize()

            PolicyType.SERVICE -> readService()

            PolicyType.WORDS -> readWords(item)

            PolicyType.BIT_DEPTH -> facts.bitDepth.let { depth -> oneOf(PolicyType.BIT_DEPTH, depth?.let { if (it > 8) "10" else "8" }) }

            PolicyType.SUBTITLES -> readSubtitles()

            PolicyType.PROTOCOL -> oneOf(
                PolicyType.PROTOCOL,
                subject.source
                    ?.protocol
                    ?.name
                    ?.lowercase(),
            )

            PolicyType.SITE -> known(subject.source?.run { providerName ?: providerId }) { it == subject.source?.providerId }

            PolicyType.FREELEECH -> readFreeleech()

            else -> null
        }

    private fun known(
        value: String?,
        isMet: (String) -> Boolean,
    ) = ItemReading(value) { if (isMet(it.value)) Fit.YES else Fit.NO }

    private fun unknown() = ItemReading(null) { Fit.MAYBE }

    /** What isn't there for sure can be there all the same. */
    private fun ItemReading.orMore(isIncomplete: Boolean): ItemReading =
        if (isIncomplete) ItemReading(value) { choice -> fit(choice).let { if (it == Fit.NO) Fit.MAYBE else it } } else this

    private val isGroupUnknown: Boolean get() = subject.isNameIncomplete && facts.name.group == null

    /** With the only [value] that it has, null when nobody knows. */
    private fun oneOf(
        type: String,
        value: String?,
        name: String? = value?.let { items.nameChoice(type, it) },
    ): ItemReading = if (value == null) unknown() else known(name) { it == value }

    /**
     * All kinds of recordings that were published. Something finer in the list counts more than only the resolution.
     *
     * Many releases of anime don't say where they're from. They count like the worst of what that usually is.
     */
    private fun readPicture(item: PolicyItem): ItemReading {
        if (quality.isUnknown) return unknown()
        val resolution = quality.resolution?.takeUnless { it.isSd }?.let { "${it.height}p" } ?: "sd"
        val source = when {
            quality.modifier == QualityModifier.REMUX -> "remux"
            quality.modifier != QualityModifier.NONE -> "other"
            quality.source == ReleaseSource.BLURAY -> "bluray"
            quality.source in WEB_SOURCES -> "web"
            quality.source == ReleaseSource.TV -> "tv"
            quality.source == ReleaseSource.DVD -> "dvd"
            else -> "other"
        }
        val isUnknown = quality.source == null && quality.modifier == QualityModifier.NONE
        val worst = if (isUnknown) item.findWorstOf(resolution) else null
        val hasFiner = item.choices.any { it.value == "$resolution/$source" }
        val isInList = item.choices.any { !it.isNever && it.value.substringBefore('/') == resolution }
        val name = items.nameChoice(PolicyType.PICTURE, resolution)
        val isCovered = isUnknown || (!hasFiner && source != "remux" && source != "other")
        val isRefusedForSource = isInList && !isCovered && !hasFiner
        return ItemReading(if (isRefusedForSource) quality.toText() else name) { choice ->
            val parts = choice.value.split('/')
            when {
                parts.first() != resolution -> Fit.NO
                isUnknown -> if (choice.value == worst) Fit.YES else Fit.MAYBE
                parts.size > 1 -> if (parts[1] == source) Fit.YES else Fit.NO
                else -> if (isCovered) Fit.YES else Fit.NO
            }
        }
    }

    /** Null when one of the [USUAL_SOURCES] isn't allowed. */
    private fun PolicyItem.findWorstOf(resolution: String): String? {
        val places = USUAL_SOURCES.map { source ->
            val value = "$resolution/$source".takeIf { finer -> choices.any { it.value == finer } } ?: resolution
            choices.indexOfFirst { !it.isNever && it.value == value }
        }
        return if (-1 in places) null else choices[places.max()].value
    }

    /** The code of a language, which can also be [PolicyLanguage.ORIGINAL] when nobody knows which one that is. */
    private fun resolve(value: String): Set<String> =
        value
            .split('+')
            .map {
                when (it) {
                    PolicyLanguage.ORIGINAL -> original ?: it
                    PolicyLanguage.SERVER -> profile.serverLanguage
                    else -> it
                }
            }.toSet()

    private fun hasLanguage(code: String): Fit {
        val languages = facts.languages
        return when {
            code == PolicyLanguage.ORIGINAL -> if (languages.hasOriginal) Fit.YES else Fit.MAYBE
            languages.has(code) -> Fit.YES
            !languages.isComplete || (original == null && languages.hasOriginal) -> Fit.MAYBE
            else -> Fit.NO
        }
    }

    private fun readLanguage(item: PolicyItem): ItemReading {
        val languages = facts.languages
        // For a title in the language of the server, the original one can't be right and wrong at the same time.
        val allowed = item.choices.filterNot { it.isNever }.map { resolve(it.value) }
        return ItemReading(description.languages) { choice ->
            val codes = resolve(choice.value)
            val fits = codes.map(::hasLanguage)
            when {
                choice.value == PolicyLanguage.ANY -> if (choice.isNever) Fit.NO else Fit.YES
                choice.isNever && codes in allowed -> Fit.NO
                Fit.NO in fits -> Fit.NO
                Fit.MAYBE in fits -> if (choice.isNever) Fit.NO else Fit.MAYBE
                languages.isComplete && languages.codes.size == codes.size -> Fit.YES
                else -> Fit.ALSO
            }
        }
    }

    private fun readGroup(): ItemReading {
        val group = facts.name.group
        return if (isGroupUnknown) unknown() else known(group) { it.equals(group, ignoreCase = true) }
    }

    private fun readGroupBefore(): ItemReading {
        val followed = subject.followedGroup ?: return ItemReading("No group yet") { if (it.value == "same") Fit.YES else Fit.NO }
        if (isGroupUnknown) return unknown()
        val group = facts.name.group
        val isSame = followed.equals(group, ignoreCase = true)
        val name = if (isSame) group else "${group ?: "Unknown"}, not $followed"
        return known(name) { it == if (isSame) "same" else "other" }
    }

    private fun readCodec(): ItemReading {
        val codec = facts.videoCodec ?: return unknown()
        val value = when (codec) {
            VideoCodec.AV1 -> "av1"
            VideoCodec.H265 -> "hevc"
            VideoCodec.H264 -> "h264"
            else -> "other"
        }
        return oneOf(PolicyType.CODEC, value, codec.toText())
    }

    private fun readHdr(): ItemReading {
        val hdr = facts.hdr
        if (hdr.isEmpty() && facts.isHdrIncomplete) return unknown()
        val main = when {
            hdr.isEmpty() -> "none"
            HdrKind.DOLBY_VISION in hdr -> if (hdr.size > 1) "dv" else "dv_only"
            HdrKind.HDR10_PLUS in hdr -> "hdr10plus"
            HdrKind.HDR10 in hdr -> "hdr10"
            else -> "hlg"
        }
        val others = buildSet {
            if (HdrKind.HDR10_PLUS in hdr) addAll(listOf("hdr10plus", "hdr10"))
            if (HdrKind.HDR10 in hdr) add("hdr10")
            if (HdrKind.HLG in hdr) add("hlg")
        }
        return manyOf(items.nameChoice(PolicyType.HDR, main), setOf(main), others).orMore(facts.isHdrIncomplete)
    }

    /** @param also what [main] includes. */
    private fun manyOf(
        name: String?,
        main: Set<String>,
        also: Set<String>,
    ) = ItemReading(name) {
        when (it.value) {
            in main -> Fit.YES
            in also -> Fit.ALSO
            else -> Fit.NO
        }
    }

    private fun readSpeakers(): ItemReading {
        val most = facts.audio.mapNotNull { it.channelCount }.maxOrNull() ?: return unknown()
        val value = when {
            most > LARGE_CHANNELS -> "7.1"
            most >= SURROUND_CHANNELS -> "5.1"
            else -> "stereo"
        }
        return oneOf(PolicyType.SPEAKERS, value)
    }

    private fun readAudio(): ItemReading {
        val formats = facts.audio.filter { it.codec != null || it.isAtmos }
        if (formats.isEmpty()) return unknown()
        val main = formats.flatMapTo(mutableSetOf()) { format ->
            listOfNotNull(
                "atmos".takeIf { format.isAtmos },
                when (format.codec) {
                    null -> null
                    in SMALL_CODECS -> "small"
                    in DTS_CODECS -> "dts"
                    else -> "lossless"
                },
            )
        }
        val also = if (main.size > 1) setOf("small") else emptySet()
        val name = listOf("atmos", "lossless", "dts", "small").first { it in main }
        return manyOf(items.nameChoice(PolicyType.AUDIO, name), main - also, also intersect main).orMore(facts.isAudioIncomplete)
    }

    /** Those that no choice of the languages asks for. */
    private fun readExtraLanguages(): ItemReading {
        val chosen = policy.items
            .find { it.type == PolicyType.LANGUAGE }
            ?.choices
            ?.filterNot { it.isNever }
            ?.map { it.value }
            ?.ifEmpty { null }
            ?: listOf(PolicyLanguage.BOTH)
        if (PolicyLanguage.ANY in chosen) return oneOf(PolicyType.EXTRA_LANGUAGES, "none")
        val wanted = chosen.flatMap(::resolve).toSet()
        val extraCount = facts.languages.codes.count { code -> wanted.none { isSameLanguage(it, code) } }
        // One of them can be the original language of the title, which nobody knows.
        val isUnknown = original == null && PolicyLanguage.ORIGINAL in wanted && extraCount == 1
        val value = when {
            isUnknown -> null
            extraCount > 0 -> "some"
            facts.languages.isComplete -> "none"
            else -> null
        }
        return oneOf(PolicyType.EXTRA_LANGUAGES, value)
    }

    private fun readSize(): ItemReading {
        val size = subject.sizeBytes?.takeIf { it > 0 } ?: return unknown()
        val range = profile.sizeRangeOf(quality, subject.runtime) ?: return unknown()
        return oneOf(PolicyType.SIZE, if (size <= range.preferred) "small" else "large")
    }

    private fun readService(): ItemReading {
        val service = facts.name.service
        // Only those from the web have one.
        if (service == null && (quality.source in WEB_SOURCES || subject.isNameIncomplete)) return unknown()
        return known(service) { it.equals(service, ignoreCase = true) }
    }

    private fun readWords(item: PolicyItem): ItemReading {
        val name = " ${facts.name.name.lowercase().replace(NO_WORD, " ")} "

        fun hasWords(text: String): Boolean {
            val words = text.lowercase().replace(NO_WORD, " ").trim()
            return words.isNotEmpty() && " $words " in name
        }
        return known(item.choices.firstOrNull { hasWords(it.value) }?.value, ::hasWords).orMore(subject.isNameIncomplete)
    }

    private fun readSubtitles(): ItemReading {
        val present = facts.subtitles ?: return unknown()
        val names = present.sorted().joinToString(" + ", transform = ::nameLanguage).ifEmpty { "None" }
        return ItemReading(names) { choice ->
            if (resolve(choice.value).all { code -> present.any { isSameLanguage(it, code) } }) Fit.YES else Fit.NO
        }.orMore(subject.isNameIncomplete)
    }

    /** Nobody counts what comes from a news server. */
    private fun readFreeleech(): ItemReading {
        val isUsenet = subject.source?.protocol == DownloadProtocol.USENET
        return oneOf(PolicyType.FREELEECH, if (isUsenet) "yes" else subject.downloadFactor?.let { if (it == 0.0) "yes" else "no" })
    }

    private companion object {
        /** The others say more than the choice, like the name of the group. */
        val NAMED_BY_CHOICE = setOf(PolicyType.PICTURE, PolicyType.LANGUAGE, PolicyType.AUDIO)

        /** Of releases that don't say it. Recordings from TV do. */
        val USUAL_SOURCES = listOf("bluray", "web")
        val catalogs = ConcurrentHashMap<String, PolicyItems>()

        fun catalogOf(serverLanguage: String): PolicyItems = catalogs.getOrPut(serverLanguage) { PolicyItems(serverLanguage) }
    }
}
