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

import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseSource
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Files of the same tier are only replaced for a difference that is worth another download. */
const val MINIMUM_POINTS_STEP = 25

private val CORRECTION_TIME = 14.days

/** What would take the place of a file: a release, or a finished download with its measured properties. */
data class Replacement(
    val release: ReleaseName,
    /** Null when the profile doesn't have its quality. */
    val tier: Int?,
    val points: Int,
    /** Everything that comes with the same download. */
    val items: Set<MetadataId>,
)

/** False when an episode of the file would be lost. Also checked again right before a file is replaced. */
fun PresentFile.isCoveredBy(broughtItems: Set<MetadataId>): Boolean = broughtItems.containsAll(items)

/** Whether a file isn't replaced by better ones anymore, only by corrections. */
fun QualityProfile.isTargetReached(
    tier: Int?,
    points: Int?,
): Boolean {
    val target = targetTier ?: return false
    val hasPoints = points == null || targetPoints == null || points >= targetPoints
    return tier != null && (tier < target || (tier == target && hasPoints))
}

/** Every reason to keep the file, empty when the [replacement] may take its place. */
fun PresentFile.refusalsFor(
    replacement: Replacement,
    profile: QualityProfile,
    now: Instant,
): List<Refusal> =
    buildList {
        if (!isCoveredBy(replacement.items)) {
            add(Refusal(RefusalReason.FILE_HAS_MORE_EPISODES, actual = replacement.items.size.toString(), expected = items.size.toString()))
        }
        if (!isBound) add(Refusal(RefusalReason.FILE_NOT_BOUND))
        val present = release
        if (present != null && present.edition.comparable() != replacement.release.edition.comparable()) {
            add(Refusal(RefusalReason.FILE_HAS_OTHER_EDITION, replacement.release.edition, present.edition))
        }
        if (present == null || !present.quality.isKnown) {
            add(Refusal(RefusalReason.FILE_SOURCE_UNKNOWN))
            return@buildList
        }
        if (profile.targetTier == null) {
            add(Refusal(RefusalReason.UPGRADES_OFF))
            return@buildList
        }
        when (findCorrection(replacement, now)) {
            Correction.YES -> return@buildList
            Correction.OF_OTHER_GROUP -> add(correctionOfOtherGroup(replacement))
            Correction.NO -> Unit
        }
        val isTargetReached = profile.isTargetReached(tier, points)
        if (isTargetReached) add(Refusal(RefusalReason.TARGET_REACHED, expected = present.quality.toText()))
        if (!isImprovedBy(replacement)) {
            // The reason that it's another group says more.
            if (none { it.reason == RefusalReason.CORRECTION_OF_OTHER_GROUP }) {
                add(Refusal(RefusalReason.FILE_AS_GOOD, replacement.release.quality.toText(), present.quality.toText()))
            }
        } else if (!isTargetReached) {
            removeAll { it.reason == RefusalReason.CORRECTION_OF_OTHER_GROUP }
        }
    }

/** Discs of that time and films of a screen all have about the same picture. */
private val SOURCES_WITHOUT_RESOLUTION = setOf(ReleaseSource.DVD, ReleaseSource.REGIONAL)

/** Whether enough is known about a file to say that another one is better. */
internal val Quality.isKnown: Boolean
    get() = source != null && (resolution != null || source.isPreRelease || source in SOURCES_WITHOUT_RESOLUTION)

private fun PresentFile.correctionOfOtherGroup(replacement: Replacement): Refusal =
    Refusal(RefusalReason.CORRECTION_OF_OTHER_GROUP, replacement.release.group, release?.group)

private fun PresentFile.isImprovedBy(replacement: Replacement): Boolean {
    val newTier = replacement.tier ?: return false
    // The profile has no place for the present file, so the qualities themselves are compared.
    val oldTier = tier ?: return release != null && compareQualities(replacement.release.quality, release.quality) > 0
    return if (points == null) newTier < oldTier else isBetter(newTier, replacement.points, oldTier, points)
}

/** Whether a release is better than another one by enough to download it as well. */
internal fun isBetter(
    tier: Int,
    points: Int,
    thanTier: Int,
    thanPoints: Int,
): Boolean = tier < thanTier || (tier == thanTier && points >= thanPoints + MINIMUM_POINTS_STEP)

private fun compareQualities(
    first: Quality,
    second: Quality,
): Int =
    compareValuesBy(
        first,
        second,
        { it.source?.isPreRelease != true },
        { it.resolution?.takeIf { resolution -> !resolution.isSd }?.height ?: 0 },
        { it.modifier != QualityModifier.NONE },
    )

private enum class Correction { YES, OF_OTHER_GROUP, NO }

/** A proper or repack of the same quality, soon after the import. */
private fun PresentFile.findCorrection(
    replacement: Replacement,
    now: Instant,
): Correction {
    val present = release ?: return Correction.NO
    val new = replacement.release
    val isCorrection = new.revision > present.revision &&
        new.quality == present.quality &&
        tier != null &&
        (points == null || replacement.points >= points) &&
        importedAt != null &&
        now - importedAt <= CORRECTION_TIME
    return when {
        !isCorrection -> Correction.NO
        new.isOnlyForOwnGroup() && !new.group.equals(present.group, ignoreCase = true) -> Correction.OF_OTHER_GROUP
        else -> Correction.YES
    }
}

/** Each group of anime counts its own versions, so a `v2` says nothing about the file of another one. */
private fun ReleaseName.isOnlyForOwnGroup(): Boolean = revision.isRepack || checksum != null || episodes is ReleaseEpisodes.Absolute

private fun String?.comparable(): String = orEmpty().lowercase().filter(Char::isLetterOrDigit)
