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

import anystream.client.AnyStreamClientException
import anystream.client.api.AcquisitionsException
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyItemInfo
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicyUse
import anystream.models.languageName
import anystream.presentation.account.count
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.settings.pages.toProblem
import anystream.presentation.settings.things.explanation
import io.ktor.http.HttpStatusCode

/** The types of items that need more than what the server says about them. */
internal const val LANGUAGE_ITEM = "language"
internal const val PICTURE_ITEM = "picture"
internal const val SUBTITLES_ITEM = "subtitles"
internal const val SAME_GROUP_ITEM = "group_before"
internal const val GROUPS_ITEM = "group"
internal const val EXTRA_LANGUAGES_ITEM = "extra_languages"

/** How much an item counts. Other points can be entered as well. */
enum class PolicyImportance(
    val points: Int,
    val label: String,
) {
    OFF(0, "Off"),
    LOW(1, "Low"),
    MEDIUM(3, "Medium"),
    HIGH(5, "High"),
    HIGHEST(10, "Highest"),
    ;

    companion object {
        /** Null for other points. */
        fun of(points: Int): PolicyImportance? = entries.find { it.points == points }
    }
}

val PolicyMissing.label: String
    get() = when (this) {
        PolicyMissing.TAKE_OTHER -> "Take another release"
        PolicyMissing.REPLACE_LATER -> "Take another one, replace it later"
        PolicyMissing.WAIT -> "Wait first, then replace it later"
        PolicyMissing.REFUSE -> "Don't download anything"
    }

private val PolicyMissing.shortText: String?
    get() = when (this) {
        PolicyMissing.TAKE_OTHER -> null
        PolicyMissing.REPLACE_LATER -> "replaced later"
        PolicyMissing.WAIT -> "waits, then replaced later"
        PolicyMissing.REFUSE -> "required"
    }

val PolicyUse.label: String
    get() = when (this) {
        PolicyUse.MOVIES -> "Movies"
        PolicyUse.SHOWS -> "Shows"
        PolicyUse.ANIME -> "Anime"
        PolicyUse.SECOND_MOVIES -> "Second version of movies"
        PolicyUse.SECOND_SHOWS -> "Second version of shows"
    }

internal val PolicyUse.help: String
    get() = when (this) {
        PolicyUse.MOVIES, PolicyUse.SHOWS -> "Everything without its own policy"
        PolicyUse.ANIME -> "Recognized by its metadata. You can change it on each title."
        PolicyUse.SECOND_MOVIES -> "Also downloads each new movie with this policy, for example in 4K next to 1080p."
        PolicyUse.SECOND_SHOWS -> "The same for new shows and anime."
    }

internal val PolicyUse.isSecond: Boolean get() = this == PolicyUse.SECOND_MOVIES || this == PolicyUse.SECOND_SHOWS

internal val PolicyUse.isForShows: Boolean get() = this != PolicyUse.MOVIES && this != PolicyUse.SECOND_MOVIES

internal val PolicyInfo.isUsed: Boolean get() = titleCount > 0 || uses.isNotEmpty()

/** Like "Used for all shows, except anime and those with their own policy." */
internal val PolicyInfo.usesText: String
    get() {
        val known = uses.filterNotNull().distinct()
        val names = known.map { use ->
            when (use) {
                PolicyUse.MOVIES -> "movies"
                PolicyUse.SHOWS -> "shows"
                PolicyUse.ANIME -> "anime"
                PolicyUse.SECOND_MOVIES -> "the second version of movies"
                PolicyUse.SECOND_SHOWS -> "the second version of shows"
            }
        }
        val exceptions = if (PolicyUse.ANIME in known) "those with their own policy" else "anime and those with their own policy"
        return when {
            known.isEmpty() && titleCount > 0 -> "Used for ${count(titleCount.toLong(), "title")}."
            known.isEmpty() -> "Not used yet."
            known.singleOrNull() == PolicyUse.MOVIES -> "Used for all movies, except $exceptions."
            known.singleOrNull() == PolicyUse.SHOWS -> "Used for all shows, except $exceptions."
            else -> "Used for ${names.joined("and")}."
        }
    }

internal fun List<String>.joined(last: String): String = if (size < 2) joinToString() else "${dropLast(1).joinToString()} $last ${last()}"

/** The texts of the server for items and their choices. */
internal class PolicyNames(
    val infos: List<PolicyItemInfo>,
) {
    private val byType = infos.associateBy { it.type }

    fun find(type: String): PolicyItemInfo? = byType[type]

    fun choice(
        type: String,
        value: String,
    ): String =
        find(type)?.choices?.find { it.value == value }?.name
            ?: if (type == LANGUAGE_ITEM || type == SUBTITLES_ITEM) languagesText(value) else value

    /** Like "AV1, then HEVC · never H.264 · replaced later". */
    fun summary(item: PolicyItem): String {
        val (never, allowed) = item.choices
            .partition { it.isNever }
            .toList()
            .map { list -> list.map { choice(item.type, it.value) } }
        val order = when {
            allowed.isNotEmpty() -> allowed.mapIndexed { index, name -> if (index == 0) name else name.withinText }.joinToString(", then ")
            never.isNotEmpty() -> "Never ${never.joined("or")}"
            else -> "Nothing chosen yet"
        }
        return listOfNotNull(
            order,
            "never ${never.joined("or")}".takeIf { allowed.isNotEmpty() && never.isNotEmpty() },
            item.missing?.shortText?.takeIf { allowed.isNotEmpty() },
        ).joinToString(" · ")
    }

    /** What a policy wants most and what it never takes, like "1080p, original and English, same group, AV1 · never H.264". */
    fun summary(policy: List<PolicyItem>): String {
        val known = policy.filter { find(it.type) != null }
        val wanted = known
            .filter { it.points > 0 && it.type != EXTRA_LANGUAGES_ITEM }
            .sortedByDescending { it.points }
            .mapNotNull { item ->
                val first = item.choices.firstOrNull { !it.isNever } ?: return@mapNotNull null
                when {
                    item.type == SAME_GROUP_ITEM -> "same group"
                    item.takesAnyPicture() -> "any quality"
                    else -> choice(item.type, first.value).withinText
                }
            }.take(SUMMARY_LENGTH)
        // The others refuse everything that they don't have, so it isn't special there.
        val never = known.filter { find(it.type)?.refusesOthers == false }.flatMap { item ->
            item.choices.filter { it.isNever }.map { choice(item.type, it.value).withinText }
        }
        return listOfNotNull(
            wanted.joinToString().replaceFirstChar(Char::titlecaseChar).ifEmpty { null },
            never.takeIf { it.isNotEmpty() }?.let { "never ${it.joined("or")}" },
        ).joinToString(" · ").replaceFirstChar(Char::titlecaseChar)
    }

    /**
     * Whether it has all resolutions, so that the first one alone would say something else. One with only some of its sources
     * doesn't count.
     */
    private fun PolicyItem.takesAnyPicture(): Boolean {
        if (type != PICTURE_ITEM) return false
        val values = find(type)?.choices.orEmpty().map { it.value }
        val resolutions = values.filter { '/' !in it }
        val allowed = choices.filterNot { it.isNever }.map { it.value }.toSet()

        fun isCovered(resolution: String): Boolean {
            val sources = values.filter { it.startsWith("$resolution/") }
            return resolution in allowed || (sources.isNotEmpty() && allowed.containsAll(sources))
        }
        return resolutions.size > 1 && resolutions.all(::isCovered)
    }

    private companion object {
        const val SUMMARY_LENGTH = 5
    }
}

/** Those of other names stay as they are, like "Dolby Vision" and "English". */
private val COMMON_WORDS = setOf(
    "Any",
    "Large",
    "Larger",
    "Lossless",
    "Lower",
    "More",
    "No",
    "None",
    "Only",
    "Original",
    "Other",
    "Same",
    "Server",
    "Small",
    "Smaller",
    "Stereo",
    "The",
    "Yes",
)

internal val String.withinText: String
    get() = if (substringBefore(' ') in COMMON_WORDS) replaceFirstChar(Char::lowercaseChar) else this

/** For codes that a person has added, like "Original and German". */
private fun languagesText(value: String): String =
    value
        .split('+')
        .map { part ->
            when (part) {
                "original" -> "Original"
                "server" -> "Language of the server"
                "any" -> "Any language"
                else -> languageName(part)
            }
        }.joined("and")

/** Why a change didn't work, with what the server says about it. */
internal fun Throwable.policyProblem(failure: String): String =
    when {
        this is AcquisitionsException -> "$failure. ${acquisitionExplanation()}"
        else -> explanation ?: toProblem("$failure. Try again.")
    }

internal val Throwable.isConflict: Boolean
    get() = (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.Conflict

internal val Throwable.isGone: Boolean
    get() = (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound
