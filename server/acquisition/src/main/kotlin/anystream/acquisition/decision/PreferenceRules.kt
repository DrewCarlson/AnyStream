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

import anystream.acquisition.release.AudioFormat
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseLanguages
import anystream.acquisition.release.ReleaseName
import anystream.models.DownloadProtocol
import anystream.models.StreamEncoding
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/** What preferences look at. */
data class PreferenceSubject(
    val release: ReleaseName,
    val sizeBytes: Long? = null,
    val downloadFactor: Double? = null,
    /** An ISO 639-2/T code, null when unknown. */
    val originalLanguage: String? = null,
    /** See [ProviderRules.multiLanguages]. */
    val multiLanguages: Set<String> = emptySet(),
    /** Of everything in it, for its size. */
    val runtime: Duration? = null,
    /** What was measured in a file, which counts more than its name. */
    val streams: List<StreamEncoding> = emptyList(),
    /** Null for a file, for which it doesn't matter anymore where it's from. */
    val source: ReleaseOffer? = null,
    val isShow: Boolean = false,
    /** Whose releases the season has until now, null when that isn't known or doesn't matter. */
    val followedGroup: String? = null,
    /** Whether the name was made by a person, so what it doesn't say isn't known. Those of releases leave out what is usual. */
    val isNameIncomplete: Boolean = false,
)

/** Where a release can be downloaded. */
data class ReleaseOffer(
    val protocol: DownloadProtocol,
    val providerId: String,
    val providerName: String? = null,
)

data class PreferenceResult(
    val points: Int,
    /** Those with [PreferenceEffect.REQUIRE] that aren't met. */
    val missing: List<Preference>,
    /** Those with [PreferenceEffect.NEVER] that are met. */
    val unwanted: List<Preference>,
)

fun QualityProfile.checkPreferences(subject: PreferenceSubject): PreferenceResult {
    val (met, others) = preferences.partition { it.matches(subject) }
    return PreferenceResult(
        points = met.filter { it.effect == PreferenceEffect.PREFER || it.effect == PreferenceEffect.AVOID }.sumOf { it.points },
        missing = others.filter { it.effect == PreferenceEffect.REQUIRE },
        unwanted = met.filter { it.effect == PreferenceEffect.NEVER },
    )
}

/** Without conditions it never applies. */
fun Preference.matches(subject: PreferenceSubject): Boolean =
    conditions.isNotEmpty() &&
        conditions.groupBy { it::class }.values.all { sameKind ->
            sameKind.any { it.isMet(subject) } && sameKind.filter { it.isRequired }.all { it.isMet(subject) }
        }

private fun PreferenceCondition.isMet(subject: PreferenceSubject): Boolean = isTrue(subject) != isNegated

private fun PreferenceCondition.isTrue(subject: PreferenceSubject): Boolean {
    val release = subject.release
    return when (this) {
        is PreferenceCondition.OfResolution -> release.quality.resolution == resolution
        is PreferenceCondition.OfSource -> release.quality.source == source
        is PreferenceCondition.OfModifier -> release.quality.modifier == modifier
        is PreferenceCondition.OfVideoCodec -> release.videoCodec == codec
        is PreferenceCondition.OfHdr -> matchesHdr(release)
        is PreferenceCondition.OfAudio -> release.audio.any { matchesAudio(it) }
        is PreferenceCondition.OfLanguage -> matchesLanguage(release.languages, subject.originalLanguage)
        is PreferenceCondition.OfService -> service.equals(release.service, ignoreCase = true)
        is PreferenceCondition.OfGroup -> group.equals(release.group, ignoreCase = true)
        is PreferenceCondition.OfEdition -> release.edition?.let { patternOf(pattern)?.containsMatchIn(it) } == true
        is PreferenceCondition.OfWords -> patternOf(pattern)?.containsMatchIn(release.name) == true
        is PreferenceCondition.OfSize -> subject.sizeBytes?.let { it in minimumBytes + 1..maximumBytes } == true
        is PreferenceCondition.OfYear -> release.year?.let { it in from..to } == true
        is PreferenceCondition.IsFreeleech -> subject.downloadFactor == 0.0
        is PreferenceCondition.OfEpisodes -> countEpisodes(release.episodes) == kind
    }
}

private fun PreferenceCondition.OfHdr.matchesHdr(release: ReleaseName): Boolean =
    when {
        kinds.isEmpty() -> release.hdr.isEmpty()
        release.hdr.none { it in kinds } -> false
        else -> !isWithoutFallback || (release.hdr - kinds).isEmpty()
    }

private fun PreferenceCondition.OfAudio.matchesAudio(format: AudioFormat): Boolean =
    (codec == null || format.codec == codec) &&
        (channels == null || format.channels == channels) &&
        (isAtmos == null || format.isAtmos == isAtmos)

/** Without a statement, it's most likely the original language. */
private fun PreferenceCondition.OfLanguage.matchesLanguage(
    languages: ReleaseLanguages,
    originalLanguage: String?,
): Boolean {
    val wanted = code ?: originalLanguage
    val hasOriginal = languages.hasOriginal || !languages.isStated
    return (wanted != null && wanted in languages.audio) || (hasOriginal && wanted == originalLanguage)
}

private fun countEpisodes(episodes: ReleaseEpisodes?): EpisodeCount? =
    when (episodes) {
        null -> null
        is ReleaseEpisodes.Numbers -> countOf(episodes.episodes)
        is ReleaseEpisodes.Absolute -> if (episodes.isPack) EpisodeCount.SEVERAL else countOf(episodes.episodes)
        is ReleaseEpisodes.Parts -> countOf(episodes.parts)
        is ReleaseEpisodes.AirDate, is ReleaseEpisodes.Special -> EpisodeCount.ONE
        is ReleaseEpisodes.Seasons, ReleaseEpisodes.CompleteSeries -> EpisodeCount.SEASON
    }

private fun countOf(episodes: List<Int>): EpisodeCount = if (episodes.size > 1) EpisodeCount.SEVERAL else EpisodeCount.ONE

private val patterns = ConcurrentHashMap<String, Result<Regex>>()

/** Null for one that isn't valid, which then finds nothing. The same few are used for every release. */
private fun patternOf(text: String): Regex? = patterns.getOrPut(text) { runCatching { Regex(text, RegexOption.IGNORE_CASE) } }.getOrNull()

/** What it's called in a refusal, language neutral. */
internal fun Preference.toText(): String =
    name ?: conditions.joinToString(" ") { condition ->
        val text = when (condition) {
            is PreferenceCondition.OfResolution -> "${condition.resolution.height}p"
            is PreferenceCondition.OfSource -> condition.source.toText()
            is PreferenceCondition.OfModifier -> condition.modifier.name
            is PreferenceCondition.OfVideoCodec -> condition.codec.name
            is PreferenceCondition.OfHdr -> condition.kinds.joinToString("/") { it.name }.ifEmpty { "SDR" }
            is PreferenceCondition.OfAudio -> condition.toText()
            is PreferenceCondition.OfLanguage -> condition.code ?: "original"
            is PreferenceCondition.OfService -> condition.service
            is PreferenceCondition.OfGroup -> condition.group
            is PreferenceCondition.OfEdition -> condition.pattern
            is PreferenceCondition.OfWords -> condition.pattern
            is PreferenceCondition.OfSize -> "${condition.minimumBytes}-${condition.maximumBytes}"
            is PreferenceCondition.OfYear -> "${condition.from}-${condition.to}"
            is PreferenceCondition.IsFreeleech -> "Freeleech"
            is PreferenceCondition.OfEpisodes -> condition.kind.name
        }
        if (condition.isNegated) "!$text" else text
    }

private fun PreferenceCondition.OfAudio.toText(): String =
    listOfNotNull(codec?.name, channels, "Atmos".takeIf { isAtmos == true }).joinToString(" ")
