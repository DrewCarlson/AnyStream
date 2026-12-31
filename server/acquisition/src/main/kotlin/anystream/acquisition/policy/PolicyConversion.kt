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
package anystream.acquisition.policy

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.PolicyItems
import anystream.acquisition.decision.PolicyLanguage
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.Preference
import anystream.acquisition.decision.PreferenceCondition
import anystream.acquisition.decision.PreferenceEffect
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.SMALL_CODECS
import anystream.acquisition.decision.WEB_SOURCES
import anystream.acquisition.release.AudioCodec
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.VideoCodec
import anystream.models.DownloadProtocol
import anystream.models.api.POLICY_CHOICES_MAX
import anystream.models.api.POLICY_POINTS_MAX
import anystream.models.api.POLICY_VALUE_LENGTH_MAX
import anystream.models.api.POLICY_WAIT_MINUTES_MAX
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy

private const val PICTURE_POINTS = 10
private const val LANGUAGE_POINTS = 5
private const val PROTOCOL_POINTS = 1

/** Profiles without a policy never stop looking for a better file. */
private const val STOP_AFTER_DAYS = 365

/** How many points of a preference are one of a policy. */
private const val PREFERENCE_POINTS = 25

/** Other programs give so few points to what they never want. */
private const val REFUSED_POINTS = -1_000

private val CODECS = mapOf(VideoCodec.AV1 to "av1", VideoCodec.H265 to "hevc", VideoCodec.H264 to "h264")
private val HDR_KINDS = mapOf(
    HdrKind.DOLBY_VISION to "dv",
    HdrKind.HDR10_PLUS to "hdr10plus",
    HdrKind.HDR10 to "hdr10",
    HdrKind.HLG to "hlg",
)

private const val DOLBY_VISION_ONLY = "dv_only"
private val DTS_AUDIO = setOf(AudioCodec.DTS, AudioCodec.DTS_ES, AudioCodec.DTS_HD)

/** Text that is looked for as it is, as [Regex.escape] writes it, or without anything that a pattern needs. */
private val QUOTED_WORDS = Regex("\\\\Q(.*)\\\\E", RegexOption.DOT_MATCHES_ALL)
private val PLAIN_WORDS = Regex("[\\p{L}\\p{N} _-]+")

/**
 * How a profile of an older version looks as a policy, as similar as possible. Its sizes aren't part of a policy and stay with the
 * profile. What a policy can't say is left out, like patterns and sizes that are preferred.
 */
fun QualityProfile.toPolicy(): ReleasePolicy {
    policy?.let { return it }
    val waits = waitMinutes > 0
    val picture = findPictures()
    val items = listOfNotNull(
        PolicyItem(
            type = PolicyType.PICTURE,
            points = PICTURE_POINTS,
            choices = picture.map { PolicyChoice(it) },
            missing = when {
                waits -> PolicyMissing.WAIT
                isReplacedUntilBest(picture) -> PolicyMissing.REPLACE_LATER
                else -> PolicyMissing.TAKE_OTHER
            },
        ).takeIf { picture.isNotEmpty() },
        toLanguageItem(),
        toProtocolItem(),
    )
    return ReleasePolicy(
        items = items + preferences.toItems(minimumPoints ?: Int.MIN_VALUE, PolicyItems(serverLanguage)),
        waitMinutes = maxOf(waitMinutes, if (preferredProtocol == null) 0 else protocolWaitMinutes)
            .takeIf { it > 0 }
            ?.coerceAtMost(POLICY_WAIT_MINUTES_MAX)
            ?: ReleasePolicy(emptyList()).waitMinutes,
        stopAfterDays = STOP_AFTER_DAYS,
    )
}

/** Files are only replaced later when the profile isn't content with less than the first choice. */
private fun QualityProfile.isReplacedUntilBest(pictures: List<String>): Boolean {
    val target = targetTier ?: return false
    val resolution = pictures.firstOrNull()?.substringBefore('/') ?: return false
    return tiers.take(target + 1).flatMap { it.qualities }.all { it.resolution.toValue() == resolution }
}

private fun QualityProfile.toLanguageItem(): PolicyItem? {
    val value = when (val language = audioLanguage) {
        AudioLanguage.Any -> return null
        AudioLanguage.Original -> PolicyLanguage.ORIGINAL
        is AudioLanguage.Chosen -> if (language.code == serverLanguage) PolicyLanguage.SERVER else language.code
    }
    return PolicyItem(PolicyType.LANGUAGE, LANGUAGE_POINTS, listOf(PolicyChoice(value)))
}

private fun QualityProfile.toProtocolItem(): PolicyItem? {
    val preferred = preferredProtocol ?: return null
    return PolicyItem(
        type = PolicyType.PROTOCOL,
        points = PROTOCOL_POINTS,
        choices = (listOf(preferred) + DownloadProtocol.entries.filter { it != preferred }).map { PolicyChoice(it.name.lowercase()) },
        missing = if (protocolWaitMinutes > 0) PolicyMissing.WAIT else PolicyMissing.TAKE_OTHER,
    )
}

/** The best one first. A resolution stands for all of its sources when nothing else comes between them. */
private fun QualityProfile.findPictures(): List<String> {
    val accepted = tiers.flatMap { it.qualities }.groupBy({ it.resolution.toValue() }, { it })
    val order = tiers.flatMap { tier -> tier.qualities.map { it.resolution.toValue() }.distinct() }.withoutRepeats()
    return order
        .flatMap { value ->
            val qualities = accepted[value].orEmpty()
            val isTogether = order.count { it == value } == 1
            when {
                value == "sd" -> listOf(value)
                isTogether && qualities.hasAllSources() -> listOfNotNull(value, "$value/remux".takeIf { qualities.any(Quality::isRemux) })
                else -> tiers.flatMap { tier -> tier.qualities.filter { it.resolution.toValue() == value }.mapNotNull(Quality::toValue) }
            }
        }.distinct()
        .take(POLICY_CHOICES_MAX)
}

private fun List<Quality>.hasAllSources(): Boolean {
    val sources = filter { it.modifier == QualityModifier.NONE }.map { it.source }
    return ReleaseSource.BLURAY in sources && ReleaseSource.TV in sources && WEB_SOURCES.any { it in sources }
}

private fun List<String>.withoutRepeats(): List<String> = filterIndexed { index, value -> index == 0 || this[index - 1] != value }

private fun Resolution?.toValue(): String = if (this == null || isSd) "sd" else "${height}p"

private fun Quality.isRemux(): Boolean = source == ReleaseSource.BLURAY && modifier == QualityModifier.REMUX

/** Null for what no policy accepts. */
private fun Quality.toValue(): String? {
    val source = when {
        isRemux() -> "remux"
        modifier != QualityModifier.NONE -> return null
        source == ReleaseSource.BLURAY -> "bluray"
        source in WEB_SOURCES -> "web"
        source == ReleaseSource.TV -> "tv"
        else -> return null
    }
    return "${resolution.toValue()}/$source"
}

/** A choice of an item, and what a preference says about it. */
private class Wish(
    val type: String,
    val value: String,
    val preference: Preference,
)

private fun List<Preference>.toItems(
    minimumPoints: Int,
    known: PolicyItems,
): List<PolicyItem> =
    flatMap { it.toWishes() }
        .groupBy { it.type }
        .mapNotNull { (type, wishes) -> toItem(type, wishes, minimumPoints, known) }

private fun toItem(
    type: String,
    wishes: List<Wish>,
    minimumPoints: Int,
    known: PolicyItems,
): PolicyItem? {
    val points = wishes
        .filter { it.preference.effect == PreferenceEffect.PREFER || it.preference.effect == PreferenceEffect.AVOID }
        .groupBy({ it.value }, { it.preference.points })
        .mapValues { (_, all) -> all.sum() }
    val required = wishes.filter { it.preference.effect == PreferenceEffect.REQUIRE }.map { it.value }.distinct()
    val never = (
        wishes.filter { it.preference.effect == PreferenceEffect.NEVER }.map { it.value } +
            points.filterValues { it <= REFUSED_POINTS || it < minimumPoints }.keys +
            // Its colors are wrong on most devices, which no place in the list says.
            points.filter { (value, count) -> value == DOLBY_VISION_ONLY && count < 0 }.keys
    ).distinct() - required.toSet()
    val liked = points.filter { (value, count) -> value !in never && count != 0 }
    // Empty for what people write themselves, where all others come after those in the list.
    val all = known
        .find(type)
        ?.choices
        .orEmpty()
        .map { it.value }
    val possible = when {
        required.isNotEmpty() -> required
        liked.isEmpty() -> emptyList()
        else -> all.ifEmpty { liked.filterValues { it > 0 }.keys.toList() } - never.toSet()
    }
    val choices = possible.sortedByDescending { points[it] ?: 0 }.map { PolicyChoice(it) } + never.map { PolicyChoice(it, isNever = true) }
    if (choices.isEmpty()) return null
    return PolicyItem(
        type = type,
        points = ((liked.values.maxOrNull() ?: 0) / PREFERENCE_POINTS).coerceIn(1, POLICY_POINTS_MAX),
        choices = choices.take(POLICY_CHOICES_MAX),
        missing = if (required.size == 1) PolicyMissing.REFUSE else PolicyMissing.TAKE_OTHER,
    )
}

/** One for each condition when any of them is enough. Nothing for what a policy doesn't know. */
private fun Preference.toWishes(): List<Wish> {
    val isSimple = conditions.none { it.isNegated } &&
        conditions.map { it::class }.distinct().size == 1 &&
        (conditions.size == 1 || conditions.none { it.isRequired })
    if (!isSimple) return emptyList()
    val found = conditions.mapNotNull { it.toChoice() }
    return if (found.size == conditions.size &&
        found.all { (_, value) -> value.length <= POLICY_VALUE_LENGTH_MAX }
    ) {
        found.map { (type, value) -> Wish(type, value, this) }
    } else {
        emptyList()
    }
}

private fun PreferenceCondition.toChoice(): Pair<String, String>? =
    when (this) {
        is PreferenceCondition.OfVideoCodec -> CODECS[codec]?.let { PolicyType.CODEC to it }
        is PreferenceCondition.OfHdr -> toValue()?.let { PolicyType.HDR to it }
        is PreferenceCondition.OfAudio -> toValue()?.let { PolicyType.AUDIO to it }
        is PreferenceCondition.OfGroup -> group.takeIf { it.isNotBlank() }?.let { PolicyType.GROUP to it.trim() }
        is PreferenceCondition.OfService -> service.takeIf { it.isNotBlank() }?.let { PolicyType.SERVICE to it.trim() }
        is PreferenceCondition.OfWords -> toWords()?.let { PolicyType.WORDS to it }
        is PreferenceCondition.IsFreeleech -> PolicyType.FREELEECH to "yes"
        else -> null
    }

private fun PreferenceCondition.OfHdr.toValue(): String? =
    when {
        kinds.isEmpty() -> "none"
        isWithoutFallback -> DOLBY_VISION_ONLY.takeIf { kinds == setOf(HdrKind.DOLBY_VISION) }
        else -> kinds.singleOrNull()?.let(HDR_KINDS::get)
    }

private fun PreferenceCondition.OfAudio.toValue(): String? =
    when {
        channels != null || isAtmos == false -> null
        isAtmos == true -> "atmos"
        codec == null -> null
        codec in SMALL_CODECS -> "small"
        codec in DTS_AUDIO -> "dts"
        else -> "lossless"
    }

private fun PreferenceCondition.OfWords.toWords(): String? =
    (QUOTED_WORDS.matchEntire(pattern)?.groupValues?.get(1) ?: pattern.takeIf { PLAIN_WORDS.matches(it) })
        ?.trim()
        ?.ifEmpty { null }
