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
package anystream.presentation.server

import anystream.models.DownloadProtocol
import anystream.models.ProviderProblem
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.SearchCategory
import anystream.models.api.QualityProfileInfo
import anystream.models.languageName
import anystream.presentation.downloads.formatBytes

private const val MANY_LANGUAGES = "MULTI"
internal const val THANKS_NEEDED = "The site needs thanks for downloads, which are off in its settings"

/** What speaks against a release, as a short sentence without a dot at the end. */
val Refusal.text: String
    get() = when (reason) {
        RefusalReason.NAME_NOT_UNDERSTOOD -> {
            "The name of the release can't be read"
        }

        RefusalReason.OTHER_TITLE -> {
            "It's another title" + actual.inBrackets()
        }

        RefusalReason.OTHER_YEAR -> {
            "It's from another year" + actual.inBrackets()
        }

        RefusalReason.UNCERTAIN_TITLE -> {
            "It could be another title with the same name"
        }

        RefusalReason.OTHER_EPISODE -> {
            "It has other episodes"
        }

        RefusalReason.UNCERTAIN_EPISODE -> {
            "It isn't clear which episode it is"
        }

        RefusalReason.TOO_MANY_EPISODES -> {
            "It has too many episodes that you don't need"
        }

        RefusalReason.PARTIAL_SEASON -> {
            "It's only a part of a season"
        }

        RefusalReason.SEVERAL_SEASONS -> {
            actual?.let { "It has $it seasons" } ?: "It has several seasons"
        }

        RefusalReason.MOVIE_IN_PARTS -> {
            "It's only a part of the movie"
        }

        RefusalReason.BONUS_MATERIAL -> {
            "It only has bonus material"
        }

        RefusalReason.NOT_AVAILABLE_YET -> {
            "It isn't available yet"
        }

        RefusalReason.SEASON_NOT_OVER -> {
            "The season isn't over yet"
        }

        RefusalReason.PUBLISHED_TOO_EARLY -> {
            "It was published before the episode aired"
        }

        RefusalReason.QUALITY_UNKNOWN -> {
            "Its quality isn't known"
        }

        RefusalReason.QUALITY_NOT_WANTED -> {
            actual?.let { "$it isn't in the policy" } ?: "Its quality isn't in the policy"
        }

        RefusalReason.REQUIRED_PREFERENCE_MISSING -> {
            "It doesn't have what the policy requires" + expected.inBrackets()
        }

        RefusalReason.UNWANTED_PREFERENCE -> {
            "It has what the policy excludes" + actual.inBrackets()
        }

        RefusalReason.REFUSED_BY_POLICY -> {
            actual?.let { "The policy doesn't allow $it" } ?: "The policy doesn't allow it"
        }

        RefusalReason.UNKNOWN_FOR_POLICY -> {
            "The name doesn't say everything that the policy asks for" + expected?.lowercase().inBrackets()
        }

        RefusalReason.TOO_FEW_POINTS -> {
            "It has too few points" + compared()
        }

        RefusalReason.OTHER_LANGUAGE -> {
            otherLanguageText()
        }

        RefusalReason.BURNED_IN_SUBTITLES -> {
            "Subtitles are part of the picture"
        }

        RefusalReason.TOO_SMALL -> {
            "It's too small for its quality" + sizes("at least")
        }

        RefusalReason.TOO_LARGE -> {
            "It's too large" + sizes("at most")
        }

        RefusalReason.SIZE_UNKNOWN -> {
            "Its size isn't known"
        }

        RefusalReason.FILE_AS_GOOD -> {
            "Your file is as good or better" + expected.inBrackets()
        }

        RefusalReason.TARGET_REACHED -> {
            "Your file already has the wanted quality" + expected.inBrackets()
        }

        RefusalReason.UPGRADES_OFF -> {
            "The policy doesn't replace files"
        }

        RefusalReason.FILE_SOURCE_UNKNOWN -> {
            "The quality of your file isn't known"
        }

        RefusalReason.FILE_NOT_BOUND -> {
            "The server only replaces files that it added itself"
        }

        RefusalReason.FILE_HAS_OTHER_EDITION -> {
            "Your file is another edition" + expected.inBrackets()
        }

        RefusalReason.FILE_HAS_MORE_EPISODES -> {
            "Your file has more episodes, which would be lost"
        }

        RefusalReason.FOR_OTHER_VERSION -> {
            expected?.let { "You have another version for $it" } ?: "You have another version for this quality"
        }

        RefusalReason.ALREADY_DOWNLOADING -> {
            "The same or a better release is already downloading"
        }

        RefusalReason.CORRECTION_OF_OTHER_GROUP -> {
            "It corrects a release of another group"
        }

        RefusalReason.ALREADY_IMPORTED -> {
            "It's already in your library"
        }

        RefusalReason.BLOCKED -> {
            "The release is blocked"
        }

        RefusalReason.TOO_FEW_SEEDERS -> {
            "It has too few seeders" + compared()
        }

        RefusalReason.PROVIDER_PAUSED -> {
            "The site isn't used at the moment"
        }

        RefusalReason.NO_CLIENT -> {
            val kind = if (expected == DownloadProtocol.USENET.name) "Usenet" else "torrents"
            "No download client is set up for $kind"
        }

        RefusalReason.NOT_ENOUGH_SPACE -> {
            val needed = actual.toSize()
            val free = expected.toSize()
            "There isn't enough space" + if (needed != null && free != null) " ($needed needed, $free free)" else ""
        }

        RefusalReason.DANGEROUS_FILE -> {
            "It contains a program or script"
        }

        RefusalReason.NOT_MONITORED -> {
            "The title isn't monitored"
        }

        RefusalReason.AUTOMATIC_DOWNLOADS_OFF -> {
            "Automatic downloads are off"
        }

        RefusalReason.WAITING_FOR_BETTER -> {
            "The server is waiting for a better release"
        }

        RefusalReason.WAITING_FOR_PROTOCOL -> {
            "The server is waiting for the preferred kind of download"
        }

        RefusalReason.FILE_GONE -> {
            "The file was deleted from your library"
        }

        RefusalReason.UNKNOWN_FILE -> {
            "Its folder has a video that isn't in your library yet"
        }

        RefusalReason.FILE_KEPT -> {
            "You chose to keep your file"
        }

        RefusalReason.EPISODE_RENUMBERED -> {
            "The episode has another number since, so its file is kept"
        }

        RefusalReason.ALREADY_DOWNLOADED -> {
            "The release was already downloaded before"
        }

        RefusalReason.TOO_MANY_ATTEMPTS -> {
            "Several other releases have failed"
        }

        RefusalReason.SPACE_UNKNOWN -> {
            "The free space isn't known"
        }

        RefusalReason.LIBRARY_DISCONNECTED -> {
            "The disk of the library isn't connected"
        }

        RefusalReason.LIBRARY_NOT_SET_UP -> {
            "Importing isn't set up for the library"
        }

        RefusalReason.MANAGED_ELSEWHERE -> {
            "Another program manages the title"
        }

        RefusalReason.THANKS_NEEDED -> {
            THANKS_NEEDED
        }

        null -> {
            "The server refused it"
        }
    }

/** Why a site didn't answer, as a short sentence without a dot at the end. Null is a problem that only newer servers know. */
val ProviderProblem?.text: String
    get() = when (this) {
        ProviderProblem.UNREACHABLE -> "The site can't be reached"
        ProviderProblem.TOO_SLOW -> "The site took too long to answer"
        ProviderProblem.BLOCKED -> "The site refuses requests from this server"
        ProviderProblem.MOVED -> "The site redirects to another address"
        ProviderProblem.LIMIT_REACHED -> "The limit of the site is reached"
        ProviderProblem.LOGIN_REFUSED -> "The site refused the sign-in"
        ProviderProblem.UNEXPECTED_ANSWER -> "The site sent an unexpected answer"
        ProviderProblem.NOT_FOUND -> "The site doesn't have the release anymore"
        ProviderProblem.THANKS_NEEDED -> THANKS_NEEDED
        null -> "The site can't be searched"
    }

private fun Refusal.otherLanguageText(): String {
    val present = actual
        ?.split(' ')
        ?.filter { it != MANY_LANGUAGES }
        ?.map(::languageName)
        .orEmpty()
    val wanted = expected?.let(::languageName)
    return when {
        present.isNotEmpty() -> "It's in ${present.joinToString()}" + wanted?.let { " instead of $it" }.orEmpty()
        wanted != null -> "It may not be in $wanted"
        else -> "It may be in another language"
    }
}

private fun Refusal.compared(): String {
    val present = actual ?: return ""
    return expected?.let { " ($present of $it)" }.orEmpty()
}

private fun Refusal.sizes(limit: String): String {
    val size = actual.toSize() ?: return ""
    return expected.toSize()?.let { " ($size, $limit $it)" } ?: " ($size)"
}

private fun String?.toSize(): String? = this?.toLongOrNull()?.let(::formatBytes)

private fun String?.inBrackets(): String = if (isNullOrBlank()) "" else " ($this)"

val SearchCategory.label: String
    get() = when (this) {
        SearchCategory.MOVIES -> "Movies"
        SearchCategory.SHOWS -> "Shows"
        SearchCategory.ANIME -> "Anime"
        SearchCategory.MUSIC -> "Music"
        SearchCategory.BOOKS -> "Books"
        SearchCategory.AUDIOBOOKS -> "Audiobooks"
        SearchCategory.GAMES -> "Games"
        SearchCategory.SOFTWARE -> "Software"
        SearchCategory.ADULT -> "Adult"
        SearchCategory.OTHER -> "Other"
    }

/** Like "Movies, shows", or how many it has. Null without any that is known. */
internal fun siteCategoriesText(categories: List<String>): String? {
    val known = SearchCategory.entries.filter { it.name in categories }.ifEmpty { return null }
    if (known.size == SearchCategory.entries.size) return "All categories"
    if (known.size > MANY_CATEGORIES) return "${known.size} categories"
    return known.joinToString { it.label.lowercase() }.replaceFirstChar(Char::titlecaseChar)
}

private const val MANY_CATEGORIES = 5

/** Like "1080p, else 720p". Null for older servers. */
val QualityProfileInfo.qualitiesText: String?
    get() {
        val resolutions = qualities
            .flatten()
            .map { quality -> quality.substringBefore(' ').takeIf { it.endsWith('p') } ?: "lower" }
            .distinct()
        return when (resolutions.size) {
            0 -> null

            1 -> "Only ${resolutions.single()}"

            2 -> resolutions.joinToString(", otherwise ")

            // The preferred one is first, which doesn't have to be the highest.
            else -> "Up to ${resolutions.maxBy { it.removeSuffix("p").toIntOrNull() ?: 0 }}"
        }
    }

/** Like "French + English" or "French + others", short enough for a label. Null when nothing is known. */
internal fun languagesLabel(codes: List<String>): String? {
    val named = codes.filter { it != MANY_LANGUAGES }.map(::languageName)
    return when {
        codes.isEmpty() -> null
        named.isEmpty() -> "Several languages"
        MANY_LANGUAGES in codes -> "${named.joinToString(" + ")} + others"
        else -> named.joinToString(" + ")
    }
}

/** What the name of a release says about its sound. Empty when it says nothing, which is usually the original language. */
fun languagesText(codes: List<String>): String {
    val named = codes.filter { it != MANY_LANGUAGES }.map(::languageName)
    return when {
        MANY_LANGUAGES !in codes -> named.joinToString()
        named.isEmpty() -> "Several languages"
        else -> "${named.joinToString()} and others"
    }
}
