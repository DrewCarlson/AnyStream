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
package anystream.acquisition.migration

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.QualityTier
import anystream.acquisition.decision.includedProfiles
import anystream.models.QualityProfileId
import kotlinx.serialization.Serializable

@Serializable
class ArrProfile(
    val id: Int,
    @Serializable(CleanText::class)
    val name: String,
    val upgradeAllowed: Boolean = false,
    /** The id of a quality or a group. */
    val cutoff: Int = 0,
    /** The worst first. */
    val items: List<ArrProfileItem>,
    /** Only Radarr has one, and newer versions can have it somewhere else. */
    val language: ArrLanguage? = null,
    val minFormatScore: Int = 0,
    val formatItems: List<ArrFormatScore> = emptyList(),
)

/** A quality, or a group of equally good ones. */
@Serializable
class ArrProfileItem(
    /** Only groups have one. */
    val id: Int? = null,
    val quality: ArrQuality? = null,
    val items: List<ArrProfileItem> = emptyList(),
    val allowed: Boolean = false,
) {
    val qualities: List<ArrQuality> get() = listOfNotNull(quality) + items.flatMap { it.qualities }

    fun has(cutoff: Int): Boolean = if (quality == null) id == cutoff || qualities.any { it.id == cutoff } else quality.id == cutoff
}

@Serializable
class ArrFormatScore(
    @Serializable(CleanText::class)
    val name: String = "",
    val score: Int = 0,
)

/** What a profile has in common with one of the server. It's stored to find out later who has changed it. */
@Serializable
data class ImportedProfile(
    /** The best one first. */
    val tiers: List<QualityTier>,
    /** See [QualityProfile.targetTier]. */
    val targetTier: Int?,
    val audioLanguage: AudioLanguage,
    val waitMinutes: Int,
) {
    /** A new one, everything else is as in the profiles that the server comes with. */
    fun toProfile(
        id: QualityProfileId,
        name: String,
    ): QualityProfile = applyTo(includedProfiles.first().copy(id = id, name = name, isDefault = false))

    fun applyTo(profile: QualityProfile): QualityProfile =
        profile.copy(
            tiers = tiers,
            targetTier = targetTier,
            targetPoints = null,
            minimumPoints = null,
            audioLanguage = audioLanguage,
            waitMinutes = waitMinutes,
        )
}

fun QualityProfile.toImported(): ImportedProfile = ImportedProfile(tiers, targetTier, audioLanguage, waitMinutes)

class ConvertedProfile(
    /** Null when it accepts nothing that the server knows. */
    val profile: ImportedProfile?,
    /** The names of what it accepts, the best first. Those in one list are equally good. */
    val qualities: List<List<String>>,
    /** Names of what isn't taken over. */
    val notImported: List<String>,
    /** The same for people, null when all is taken over. */
    val note: String?,
)

/** @param waitMinutes how long the program waits for a better release. */
fun ArrProfile.convert(
    waitMinutes: Int,
    values: ArrValues,
): ConvertedProfile {
    val accepted = items.withIndex().filter { it.value.allowed }.reversed()
    val known = accepted.filter { (_, item) -> item.qualities.any { it.id in values.qualities } }
    val tiers = known.map { (_, item) -> QualityTier(item.qualities.flatMapTo(linkedSetOf()) { values.qualities[it.id].orEmpty() }) }
    // The target doesn't have to be accepted itself, everything from there on is good enough then.
    val target = items.indexOfFirst { it.has(cutoff) }
    val targetTier = known.indexOfLast { it.index >= target }.coerceAtLeast(0)

    val audioLanguage = if (language == null) AudioLanguage.Original else values.findAudioLanguage(language.id)
    val unknown = accepted.flatMap { it.value.qualities }.filter { it.id !in values.qualities }.map { it.name }
    val formats = formatItems.filter { it.score != 0 }
    val notes = listOfNotNull(
        "The quality ${unknown.joinToString(" and ")} isn't imported.".takeIf { unknown.isNotEmpty() },
        "The language ${language?.name} isn't known, so it uses the original one.".takeIf { audioLanguage == null },
        when (formats.size) {
            0 -> null
            1 -> "Prefers or avoids one format. It isn't imported."
            else -> "Prefers or avoids ${formats.size} formats. They aren't imported."
        },
        "Needs at least $minFormatScore points, which isn't imported.".takeIf { minFormatScore != 0 },
    )
    return ConvertedProfile(
        profile = ImportedProfile(
            tiers = tiers,
            targetTier = targetTier.takeIf { upgradeAllowed },
            audioLanguage = audioLanguage ?: AudioLanguage.Original,
            waitMinutes = waitMinutes,
        ).takeIf { tiers.isNotEmpty() },
        qualities = known.map { (_, item) -> item.qualities.filter { it.id in values.qualities }.map { it.name } },
        notImported = unknown + formats.map { "${it.name} (${if (it.score > 0) "+" else ""}${it.score})" },
        note = notes.joinToString(" ").ifEmpty { null },
    )
}
