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
import anystream.models.ChosenBy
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
    override val tier: Int?,
    override val points: Int,
    /** Everything that comes with the same download. */
    val items: Set<MetadataId>,
    override val score: PolicyScore? = null,
) : Graded {
    constructor(release: ReleaseName, grade: Grade, items: Set<MetadataId>) : this(release, grade.tier, grade.points, items, grade.score)
}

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
        if (profile.policy != null && present?.is3d == true && !replacement.release.is3d) {
            add(Refusal(RefusalReason.FILE_HAS_OTHER_EDITION, actual = null, expected = "3D"))
        }
        if (present == null || !isQualityKnown(profile)) {
            add(Refusal(RefusalReason.FILE_SOURCE_UNKNOWN))
            return@buildList
        }
        val grading = profile.grading
        if (!grading.replacesFiles) {
            add(Refusal(RefusalReason.UPGRADES_OFF))
            return@buildList
        }
        when (findCorrection(replacement, grading, now)) {
            Correction.YES -> return@buildList
            Correction.OF_OTHER_GROUP -> add(correctionOfOtherGroup(replacement))
            Correction.NO -> Unit
        }
        val isTargetReached = grading.isFinished(this@refusalsFor, comparedSince, now)
        if (isTargetReached) add(Refusal(RefusalReason.TARGET_REACHED, expected = present.quality.toText()))
        if (!grading.improves(replacement, this@refusalsFor)) {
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

/** For a policy, the resolution says enough about what the server has picked itself. */
internal fun PresentFile.isQualityKnown(profile: QualityProfile): Boolean {
    val quality = release?.quality ?: return false
    val isPickedByServer = chosenBy == ChosenBy.SERVER || chosenBy == ChosenBy.SEARCH_NOW
    return quality.isKnown ||
        (profile.policy != null && isBound && isPickedByServer && ownSince == null && quality.resolution != null)
}

/** With a policy, what a person has picked stays until a person picks something else. */
internal fun PresentFile.isPickedByPerson(profile: QualityProfile): Boolean = profile.policy != null && chosenBy == ChosenBy.PERSON

private fun PresentFile.correctionOfOtherGroup(replacement: Replacement): Refusal =
    Refusal(RefusalReason.CORRECTION_OF_OTHER_GROUP, replacement.release.group, release?.group)

/** Whether a release is better than another one by enough to download it as well. */
internal fun isBetter(
    tier: Int,
    points: Int,
    thanTier: Int,
    thanPoints: Int,
): Boolean = tier < thanTier || (tier == thanTier && points >= thanPoints + MINIMUM_POINTS_STEP)

internal fun compareQualities(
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
    grading: Grading,
    now: Instant,
): Correction {
    val present = release ?: return Correction.NO
    // Nobody knows whether it's really from there.
    if (ownSince != null) return Correction.NO
    val new = replacement.release
    val isCorrection = new.revision > present.revision &&
        new.quality == present.quality &&
        grading.canCorrect(replacement, this) &&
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
