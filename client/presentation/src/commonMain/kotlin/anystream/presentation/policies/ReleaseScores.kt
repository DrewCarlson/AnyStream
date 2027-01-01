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
package anystream.presentation.policies

import anystream.client.findNumberStyle
import anystream.models.DownloadProtocol
import anystream.models.api.FoundRelease
import anystream.models.api.NumberStyle
import anystream.models.api.ReleaseScore
import anystream.models.api.ReleaseScorePart
import anystream.models.api.ScoredRelease
import kotlin.math.abs

/** How well a release fits the policy, for its row and the details. */
class ReleaseScoreModel(
    /** Like "89%". */
    val percentText: String,
    /** Like "4K", null when the policy allows it. */
    val refused: String?,
    val parts: List<ReleaseScorePartModel>,
) {
    /** What stands next to the group. */
    val text: String get() = refused?.let { "Refused: $it" } ?: percentText
}

class ReleaseScorePartModel(
    val type: String,
    /** Like "Video codec". */
    val name: String,
    /** Like "H.264", null when the name of the release doesn't say it. */
    val value: String?,
    /** Like "1.5 / 3". */
    val points: String,
    /** Of the bar, from 0 to 1. */
    val share: Float,
) {
    /** Like "Video codec: H.264". */
    val label: String get() = "$name: ${value ?: "not in the name"}"
}

/** The server only has the name of the item when nobody knows more. */
private val ReleaseScore.refusedText: String?
    get() = refused?.let { text -> parts.find { it.value == null && it.name == text }?.let { "unknown ${it.nameInText}" } ?: text }

/** Items that are off are left out. */
internal fun ReleaseScore.toModel(numbers: NumberStyle = findNumberStyle()) =
    ReleaseScoreModel(
        percentText = "$percent%",
        refused = refusedText,
        parts = parts.filter { it.maximum > 0 }.map { part ->
            ReleaseScorePartModel(
                type = part.type,
                name = part.name,
                value = part.value,
                points = "${numbers.format(part.points)} / ${part.maximum}",
                share = (part.points / part.maximum).toFloat().coerceIn(0f, 1f),
            )
        },
    )

private val GROUP_AT_END = Regex("-([A-Za-z0-9]+)(?:\\.(?:mkv|mp4|avi))?$")

/** Words with a hyphen at the end of a name, whose second half isn't a group. */
private val WORD_AT_END = Regex(
    "(?:^|[^a-z0-9])(?:web-(?:dl|rip|hd)|blu-ray|b[dr]-rip|dvd-rip|hd-(?:rip|tv|ma)|dts-(?:hd|es|x|ma)|e-ac-?3|ac-3|h-26[45])" +
        "(?:\\.(?:mkv|mp4|avi))?$",
    RegexOption.IGNORE_CASE,
)

/** Older servers don't tell it. */
internal fun groupInName(name: String): String? =
    if (WORD_AT_END.containsMatchIn(name)) null else GROUP_AT_END.find(name)?.groupValues?.get(1)

internal val ScoredRelease.shownGroup: String? get() = group ?: groupInName(title)

/** Null without a policy. */
internal fun FoundRelease.toScored(): ScoredRelease? =
    score?.let { ScoredRelease(title, labels.ifEmpty { listOfNotNull(quality) }, it, group) }

/** The server prefers a worse release over one with fewer. */
private const val RELIABLE_SEEDERS = 3

internal val FoundRelease.hasTooFewSeeders: Boolean
    get() = protocol == DownloadProtocol.TORRENT && (seeders ?: 0) < RELIABLE_SEEDERS

/** Points are rounded to one decimal place, so smaller differences don't exist. */
private const val SMALLEST_DIFFERENCE = 0.05
private const val NO_DIFFERENCE = 1e-6
private const val MOST_REASONS = 2

private class Difference(
    val part: ReleaseScorePart,
    /** Of the first release over the second. */
    val points: Double,
)

/** What is taken of releases in the order of the server, and why. */
internal fun explainPicks(releases: List<ScoredRelease>): String {
    val allowed = releases.filter { it.score.refused == null }
    return when {
        releases.isEmpty() -> "There are no releases to compare."
        allowed.isEmpty() -> "No release fits this policy."
        allowed.size == 1 && releases.size == 1 -> "${allowed.first().shownGroup ?: "This release"} is taken."
        allowed.size == 1 -> "${allowed.first().shownGroup ?: "The first release"} is taken. No other release fits this policy."
        else -> explainPick(allowed[0], allowed[1])
    }
}

/**
 * Why the server prefers the [first] release, like "FOX wins over LYNX because of the same group, although LYNX is better in video
 * codec."
 *
 * @param isForSeeders whether the [second] has too few seeders and the [first] has enough, null when nobody knows.
 */
fun explainPick(
    first: ScoredRelease,
    second: ScoredRelease,
    isForSeeders: Boolean? = null,
): String {
    val (winner, other) = namesOf(first, second)
    second.score.refusedText?.let { return "$winner wins over $other because the policy refuses $it." }
    val others = second.score.parts.associateBy { it.type }
    val differences = first.score.parts
        .map { Difference(it, it.points - (others[it.type]?.points ?: 0.0)) }
        .filter { it.points > SMALLEST_DIFFERENCE || it.points < -SMALLEST_DIFFERENCE }
    val better = differences.filter { it.points > 0 }.sortedByDescending { it.points }
    val worse = differences.filter { it.points < 0 }.minByOrNull { it.points }
    // Something else than the policy decides then.
    val total = differences.sumOf { it.points }
    val isBehind = total < -SMALLEST_DIFFERENCE * first.score.parts.size
    val hasOtherSubtitles = second.score.hasOnlyForeignSubtitles && !first.score.hasOnlyForeignSubtitles
    return when {
        hasOtherSubtitles && total < NO_DIFFERENCE -> {
            "$winner wins over $other because $other only has subtitles in other languages."
        }

        isBehind && isForSeeders != false -> {
            "$winner wins over $other because $other has too few seeders, although it fits better."
        }

        // Of one group, the server takes the release that is like the present files.
        isBehind && first.shownGroup?.equals(second.shownGroup, ignoreCase = true) == true -> {
            "$winner wins over $other because it's more like the other files of the season, although $other fits better."
        }

        isBehind -> {
            "$winner is taken, although $other fits better."
        }

        better.isEmpty() || abs(total) < NO_DIFFERENCE -> {
            "$winner and $other fit equally well. A corrected release or the one with more seeders is taken."
        }

        else -> {
            val reasons = better.take(MOST_REASONS).map { it.part.reason }.joined("and")
            val exception = worse?.let { ", although ${it.part.advantageOf(other)}" }.orEmpty()
            "$winner wins over $other because of $reasons$exception."
        }
    }
}

/** Two of one group need something that tells them apart. */
private fun namesOf(
    first: ScoredRelease,
    second: ScoredRelease,
): Pair<String, String> {
    val group = first.shownGroup
    val other = second.shownGroup
    if (group != null && other != null && !group.equals(other, ignoreCase = true)) return group to other
    val label = first.labels.firstOrNull { it !in second.labels }
    val otherLabel = second.labels.firstOrNull { it !in first.labels }
    return when {
        group != null && other != null && label != null && otherLabel != null -> "$group ($label)" to "$other ($otherLabel)"
        group != null && other == null -> group to "the next release"
        group == null && other != null -> "This release" to other
        else -> "This release" to "the next one"
    }
}

private val ReleaseScorePart.nameInText: String
    get() = if (name.getOrNull(1)?.isLowerCase() == true) name.replaceFirstChar(Char::lowercaseChar) else name

private val ReleaseScorePart.reason: String
    get() = when (type) {
        SAME_GROUP_ITEM -> "the same group"
        GROUPS_ITEM -> "the preferred group"
        else -> nameInText
    }

private fun ReleaseScorePart.advantageOf(release: String): String =
    when (type) {
        SAME_GROUP_ITEM -> "$release is of the same group"
        GROUPS_ITEM -> "$release is of a preferred group"
        EXTRA_LANGUAGES_ITEM -> "$release has $nameInText"
        else -> "$release is better in $nameInText"
    }
