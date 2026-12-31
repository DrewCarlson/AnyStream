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

import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleaseScore
import anystream.models.api.ReleaseScorePart
import kotlin.math.roundToInt

private const val HUNDREDTHS = 100

/** What a release or file has of one item of a policy. */
data class PolicyPart(
    val item: PolicyItem,
    /** Of the item, like "Video codec". */
    val name: String,
    /** What it has, for people. Null when nobody knows. */
    val value: String?,
    /** The best choice that it certainly has, 0 is the first one. Null for none. */
    val place: Int?,
    /** The best choice that it can have. The same as [place] when everything is known. */
    val possiblePlace: Int?,
    /** The steps from all points down to none. */
    val steps: Int,
    /** Whether the policy refuses it. */
    val isRefused: Boolean = false,
    /** Whether it could be refused, but nobody knows. */
    val isUnsure: Boolean = false,
) {
    /** 0 for an item that only says what is refused. */
    val maximum: Int get() = if (steps < 0) 0 else item.points

    /** In hundredths. What isn't known counts like nothing. */
    val points: Int = countPoints(place)

    /** Those it would have at best. */
    val possiblePoints: Int = countPoints(possiblePlace)

    val isWaitedFor: Boolean get() = maximum > 0 && item.missing == PolicyMissing.WAIT

    /** Whether a file without the first choice is replaced later. */
    val isImproved: Boolean get() = isWaitedFor || (maximum > 0 && item.missing == PolicyMissing.REPLACE_LATER)

    private fun countPoints(place: Int?): Int =
        when {
            place == null || steps < 0 -> 0
            place == 0 -> item.points * HUNDREDTHS
            else -> (item.points * HUNDREDTHS * (steps - place).toDouble() / steps).roundToInt()
        }

    /** What isn't known on either side is never better. */
    fun isBetterThan(old: PolicyPart): Boolean = place != null && place < (old.possiblePlace ?: Int.MAX_VALUE)
}

/** How well a release or file fits a policy. */
data class PolicyScore(
    val parts: List<PolicyPart>,
    /** What no policy accepts, like a copy from a cinema. */
    val unusable: String? = null,
    /** Whether nobody on the server most likely understands it, neither the sound nor the subtitles. */
    val hasOnlyForeignSubtitles: Boolean = false,
) {
    /** In hundredths, so that equal ones compare equal. */
    val points: Int = parts.sumOf { it.points }
    val maximum: Int = parts.sumOf { it.maximum } * HUNDREDTHS
    val percent: Int get() = if (maximum == 0) HUNDREDTHS else (points * HUNDREDTHS.toDouble() / maximum).roundToInt()

    /** Whether something that is worth waiting for isn't there for sure. */
    val mustWait: Boolean get() = hasOnlyForeignSubtitles || parts.any { it.isWaitedFor && it.place != 0 }

    /** Whether nothing that is replaced later can be missing. */
    val hasAllImproved: Boolean get() = !hasOnlyForeignSubtitles && parts.none { it.isImproved && it.place != 0 }

    /** Whether nothing is known to be missing. What nobody knows about a file doesn't get better by looking for another one. */
    val isFulfilled: Boolean get() = parts.none { it.isImproved && it.possiblePlace != 0 }

    val refused: String? get() = unusable ?: parts.firstOrNull { it.isRefused }?.let { it.value ?: it.name }

    /**
     * Whether it's better than the [old] one by enough to replace it. It has to win by what is certain against all that the old one
     * could have, so no order of releases ever leads back to the same one.
     */
    fun improves(old: PolicyScore): Boolean {
        val new = ofFile().associateBy { it.item.type }
        val present = old.ofFile().filter { it.item.type in new }
        val picture = present.find { it.item.type == PolicyType.PICTURE }
        val hasWorsePicture = picture != null &&
            (new.getValue(picture.item.type).place ?: Int.MAX_VALUE) > (picture.possiblePlace ?: Int.MAX_VALUE)
        return !hasWorsePicture &&
            new.values.sumOf { it.points } > old.ofFile().sumOf { it.possiblePoints } &&
            present.any { it.isImproved && new.getValue(it.item.type).isBetterThan(it) }
    }

    /**
     * Whether the corrected release isn't worse, and what nobody knows about it can't be something that the [old] one has.
     *
     * @param isOfSameGroup a group makes its correction like the release before, also when the name says less about it.
     */
    fun canCorrect(
        old: PolicyScore,
        isOfSameGroup: Boolean,
    ): Boolean {
        val new = ofFile()
        val present = old.ofFile().associateBy { it.item.type }
        val points = present.values.sumOf { it.points }
        if (isOfSameGroup) return new.sumOf { it.possiblePoints } >= points
        return new.all { it.place != null || (present[it.item.type]?.points ?: 0) == 0 } && new.sumOf { it.points } >= points
    }

    /** Without what only matters for a download. */
    private fun ofFile(): List<PolicyPart> = parts.filter { it.item.type !in PolicyType.OF_DOWNLOADS }

    fun toModel(): ReleaseScore =
        ReleaseScore(
            percent = percent,
            parts = parts.filter { it.maximum > 0 }.map {
                ReleaseScorePart(it.item.type, it.name, (it.points / 10.0).roundToInt() / 10.0, it.maximum, it.value)
            },
            refused = refused,
            hasOnlyForeignSubtitles = hasOnlyForeignSubtitles,
        )
}
