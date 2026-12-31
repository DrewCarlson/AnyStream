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
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.VideoCodec
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import kotlin.time.Instant

/** How many points the first of a preference gets for each point of the policy. */
private const val PREFERENCE_POINTS = 25

private val PLAIN_SOURCES = listOf(ReleaseSource.WEB_DL, ReleaseSource.WEB_RIP, ReleaseSource.BLURAY, ReleaseSource.TV)
private val IMPROVED = setOf(PolicyMissing.REPLACE_LATER, PolicyMissing.WAIT)
private val CODECS = mapOf("av1" to VideoCodec.AV1, "hevc" to VideoCodec.H265, "h264" to VideoCodec.H264)
private val HDR_KINDS = mapOf(
    "dv" to HdrKind.DOLBY_VISION,
    "hdr10plus" to HdrKind.HDR10_PLUS,
    "hdr10" to HdrKind.HDR10,
    "hlg" to HdrKind.HLG,
)

/**
 * The profile with this [policy]. Everything else of it is made as similar as possible, for older versions of the server and for what
 * only shows the qualities.
 *
 * @param savedAt files that were imported before aren't compared with it. Null when they are.
 */
fun QualityProfile.withPolicy(
    policy: ReleasePolicy,
    savedAt: Instant?,
): QualityProfile {
    val items = policy.items.filter { it.points > 0 }
    val picture = items.find { it.type == PolicyType.PICTURE }
    val hasFixedPicture = picture?.missing?.let { it in IMPROVED || it == PolicyMissing.REFUSE } == true
    return copy(
        tiers = picture?.findTiers()?.ifEmpty { null } ?: qualityTiers(ResolutionClass.entries.toSet(), hasRemux = true),
        targetTier = if (hasFixedPicture) 0 else null,
        targetPoints = null,
        minimumPoints = null,
        audioLanguage = items.find { it.type == PolicyType.LANGUAGE }.toAudioLanguage(serverLanguage),
        waitMinutes = if (items.any { it.missing == PolicyMissing.WAIT }) policy.waitMinutes else 0,
        preferredProtocol = null,
        protocolWaitMinutes = 0,
        sizes = sizes.ifEmpty { defaultSizeLimits() },
        preferences = policy.items.flatMap { it.toPreferences() },
        policy = policy,
        policySavedAt = savedAt,
    )
}

/** The points and reasons for one release or file. Null for a profile without a policy. */
fun QualityProfile.score(subject: PreferenceSubject): PolicyScore? = grading.grade(subject).score

/**
 * The parts that depend on where a release is downloaded, which can be different for the same one at another site. Null when the
 * policy doesn't look at that.
 */
internal fun QualityProfile.scoreOffer(subject: PreferenceSubject): PolicyScore? {
    val items = policy?.items?.filter { it.type in PolicyType.OF_DOWNLOADS }?.ifEmpty { null } ?: return null
    return PolicyReader(this, policy.copy(items = items), subject).score()
}

/** ISO 639-2/T codes of those that somebody has chosen by name. */
internal val QualityProfile.chosenLanguages: List<String>
    get() = policy
        ?.items
        ?.find { it.type == PolicyType.LANGUAGE }
        ?.allowed
        ?.flatMap { it.value.split('+') }
        ?.map { if (it == PolicyLanguage.SERVER) serverLanguage else it }
        ?.filter { it != PolicyLanguage.ORIGINAL && it != PolicyLanguage.ANY }
        ?.distinct()
        .orEmpty()

private val PolicyItem.allowed: List<PolicyChoice> get() = choices.filterNot { it.isNever }

/** One for each choice. A quality that two of them have only counts for the finer one. */
private fun PolicyItem.findTiers(): List<QualityTier> {
    val finer = choices.filter { '/' in it.value }.flatMapTo(mutableSetOf()) { qualitiesOf(it.value) }
    val refused = choices.filter { it.isNever }.flatMapTo(mutableSetOf()) { qualitiesOf(it.value) } -
        allowed.filter { '/' in it.value }.flatMapTo(mutableSetOf()) { qualitiesOf(it.value) }
    return allowed
        .map { choice -> qualitiesOf(choice.value).let { if ('/' in choice.value) it else it - finer } - refused }
        .filter { it.isNotEmpty() }
        .map(::QualityTier)
}

private fun qualitiesOf(value: String): Set<Quality> {
    val resolutions = when (value.substringBefore('/')) {
        "2160p" -> listOf(Resolution.P2160)
        "1080p" -> listOf(Resolution.P1080)
        "720p" -> listOf(Resolution.P720)
        "sd" -> listOf(null, Resolution.P480, Resolution.P576)
        else -> emptyList()
    }
    val sources = when (value.substringAfter('/', "")) {
        "" -> PLAIN_SOURCES + ReleaseSource.DVD
        "bluray", "remux" -> listOf(ReleaseSource.BLURAY)
        "web" -> listOf(ReleaseSource.WEB_DL, ReleaseSource.WEB_RIP)
        "tv" -> listOf(ReleaseSource.TV)
        else -> emptyList()
    }
    val modifier = if (value.endsWith("/remux")) QualityModifier.REMUX else QualityModifier.NONE
    return resolutions.flatMapTo(linkedSetOf()) { resolution -> sources.map { Quality(resolution, it, modifier) } }
}

/** What every choice has in common. */
private fun PolicyItem?.toAudioLanguage(serverLanguage: String): AudioLanguage {
    val choices = this
        ?.allowed
        ?.map { it.value.split('+') }
        .orEmpty()
        .ifEmpty { return AudioLanguage.Any }
    val common = choices.reduce { first, second -> first.filter { it in second } }
    return when (val language = common.firstOrNull()) {
        null, PolicyLanguage.ANY -> AudioLanguage.Any
        PolicyLanguage.ORIGINAL -> AudioLanguage.Original
        PolicyLanguage.SERVER -> AudioLanguage.Chosen(serverLanguage)
        else -> AudioLanguage.Chosen(language)
    }
}

/** Those that preferences know as well. */
private fun PolicyItem.toPreferences(): List<Preference> {
    val count = allowed.size
    return choices.mapNotNull { choice ->
        val condition = toCondition(choice.value) ?: return@mapNotNull null
        val place = allowed.indexOf(choice)
        val points = this.points * PREFERENCE_POINTS * (count - place) / count.coerceAtLeast(1)
        when {
            choice.isNever -> Preference(conditions = listOf(condition), effect = PreferenceEffect.NEVER)
            points <= 0 -> null
            else -> Preference(conditions = listOf(condition), effect = PreferenceEffect.PREFER, points = points)
        }
    }
}

private fun PolicyItem.toCondition(value: String): PreferenceCondition? =
    when (type) {
        PolicyType.CODEC -> CODECS[value]?.let { PreferenceCondition.OfVideoCodec(it) }
        PolicyType.GROUP -> PreferenceCondition.OfGroup(value)
        PolicyType.SERVICE -> PreferenceCondition.OfService(value)
        PolicyType.WORDS -> value.takeIf { it.isNotBlank() }?.let { PreferenceCondition.OfWords(Regex.escape(it)) }
        PolicyType.HDR if value == "dv_only" -> PreferenceCondition.OfHdr(setOf(HdrKind.DOLBY_VISION), isWithoutFallback = true)
        PolicyType.HDR if value == "none" -> PreferenceCondition.OfHdr(emptySet())
        PolicyType.HDR -> HDR_KINDS[value]?.let { PreferenceCondition.OfHdr(setOf(it)) }
        PolicyType.AUDIO if value == "atmos" -> PreferenceCondition.OfAudio(isAtmos = true)
        PolicyType.AUDIO if value == "dts" -> PreferenceCondition.OfAudio(AudioCodec.DTS)
        else -> null
    }
