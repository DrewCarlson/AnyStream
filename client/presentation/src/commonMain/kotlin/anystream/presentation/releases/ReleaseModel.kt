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
package anystream.presentation.releases

import anystream.models.DownloadProtocol
import anystream.models.api.DEFAULT_EPISODE_ORDER
import anystream.models.api.FoundRelease
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchedProvider
import anystream.models.api.SearchedProviderState
import anystream.presentation.account.count
import anystream.presentation.account.timeAgo
import anystream.presentation.downloads.formatBytes
import anystream.presentation.server.languagesText
import anystream.presentation.server.text
import anystream.presentation.settings.things.toDayAndTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** What can be done with a release. */
enum class ReleaseAction {
    DOWNLOAD,

    /** Although something speaks against it. */
    DOWNLOAD_ANYWAY,
}

/** One found release. */
class ReleaseModel(
    val id: String,
    /** The complete name of the release. */
    val name: String,
    /** Like "1080p WEB-DL". */
    val quality: String,
    /** Like "Season 1" or "S1 E2", null for a movie. */
    val part: String?,
    /** Size, seeders or age, languages and sites. */
    val details: List<String>,
    /** All of them, the first one is the most important. Empty for a release that suits. */
    val reasons: List<String>,
    /** Null when nobody can download it. */
    val action: ReleaseAction?,
    /** What happens to the files of the library. */
    val note: String?,
    /** Like "Also brings back 2 deleted episodes", null when it doesn't. */
    val warning: String?,
    /** When it isn't clear which episodes its numbers mean. */
    val episodeChoices: List<EpisodeChoiceModel>,
    val facts: List<Pair<String, String>>,
    /** The pages about it. */
    val links: List<ReleaseLink>,
    val isAdding: Boolean = false,
    val isAdded: Boolean = false,
    val release: FoundRelease,
) {
    val isSuitable: Boolean get() = reasons.isEmpty()
}

class ReleaseLink(
    val siteName: String,
    val url: String,
)

class EpisodeChoiceModel(
    /** For the server. */
    val order: String,
    val label: String,
)

/** Releases can be years old, so that days don't say much. */
private fun ageText(age: Duration): String {
    val days = age.inWholeDays
    return when {
        days >= 2 * DAYS_PER_YEAR -> "${days / DAYS_PER_YEAR} years ago"
        days >= 60 -> "${days / DAYS_PER_MONTH} months ago"
        else -> timeAgo(age).lowercase()
    }
}

private val PART_IN_NAME = Regex(
    "(?:^|[^A-Z0-9])S(\\d{1,2})(?:(?:-S?(\\d{1,2}))|(?:[ ._]?E(\\d{1,3})(?:(?:-E?|E)(\\d{1,3}))?))?(?![A-Z0-9])",
    RegexOption.IGNORE_CASE,
)

/** Releases of a show can only differ by it. */
internal fun partInName(name: String): String? {
    val match = PART_IN_NAME.find(name) ?: return null
    val (season, lastSeason, episode, lastEpisode) = match.groupValues.drop(1).map { it.toIntOrNull() }
    return when {
        season == null -> null
        episode != null -> "S$season E$episode" + lastEpisode?.let { "–$it" }.orEmpty()
        lastSeason != null -> "Seasons $season–$lastSeason"
        season == 0 -> "Specials"
        else -> "Season $season"
    }
}

private const val DAYS_PER_YEAR = 365
private const val DAYS_PER_MONTH = 30

/** How far a search is. */
class SearchStatus(
    val isSearching: Boolean,
    /** Like "1 of 3 sites finished", null before anything is known. */
    val text: String?,
    /** Like "1337x: The site can't be reached". */
    val failures: List<String>,
)

/** @param isAdding whether this release is sent to a download client at the moment. */
internal fun FoundRelease.toModel(
    isAdding: Boolean = false,
    isAdded: Boolean = false,
    orderNames: Map<String, String> = emptyMap(),
    now: Instant = Clock.System.now(),
): ReleaseModel {
    // Reasons that nobody can ignore say why there is no button, so they come first.
    val sorted = refusals.sortedBy { it.reason?.canBeIgnored != false }
    val languages = languagesText(languages)
    val age = publishedAt?.let { ageText(now - it) }
    val seeding = seeders?.let { count(it.toLong(), "seeder") }
    val size = sizeBytes?.takeIf { it > 0 }?.let(::formatBytes)
    val sites = locations.map { it.providerName }.distinct()
    val episodes = items.size.takeIf { it > 1 }?.let { "$it episodes" }
    val hasSeveral = items.size > 1
    return ReleaseModel(
        id = id,
        name = title,
        quality = quality ?: "Unknown quality",
        part = partInName(title),
        details = listOfNotNull(
            episodes,
            size,
            if (protocol == DownloadProtocol.USENET) age else seeding ?: age,
            languages.ifEmpty { null },
            sites.joinToString().ifEmpty { null },
        ),
        reasons = sorted.map { it.text },
        action = when {
            !canDownload -> null
            isAccepted -> ReleaseAction.DOWNLOAD
            else -> ReleaseAction.DOWNLOAD_ANYWAY
        },
        note = when {
            !canDownload -> null
            needsToKeepOthers -> if (hasSeveral) "It's added next to your present files." else "It's added next to your present file."
            replacesFiles && hasSeveral -> "It replaces your present files, which stay in the recycle bin for 7 days."
            replacesFiles -> "It replaces your present file, which stays in the recycle bin for 7 days."
            else -> null
        },
        warning = deletedEpisodeCount.takeIf { canDownload && it > 0 }?.let {
            "Also brings back ${count(it.toLong(), "deleted episode")}"
        },
        episodeChoices = episodeChoices.map { choice ->
            val name = orderNames[choice.order] ?: if (choice.order == DEFAULT_EPISODE_ORDER) "Usual order" else "Another order"
            EpisodeChoiceModel(choice.order, "$name · ${count(choice.episodeIds.size.toLong(), "episode")}")
        },
        facts = listOfNotNull(
            episodes?.let { "Episodes" to "${items.size}" },
            size?.let { "Size" to it },
            seeders?.let { "Seeders" to listOfNotNull("$it", leechers?.let { "$it leechers" }).joinToString(" · ") },
            age?.let { "Published" to it.replaceFirstChar(Char::titlecaseChar) },
            grabs?.let { "Downloads" to "$it" },
            languages.takeIf { it.isNotEmpty() }?.let { "Language" to it },
            (if (sites.size == 1) "Site" else "Sites").let { it to sites.joinToString() }.takeIf { sites.isNotEmpty() },
        ),
        links = locations
            .mapNotNull { location ->
                val url = location.detailsUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                url?.let { ReleaseLink(location.providerName, it) }
            }.distinctBy { it.url },
        isAdding = isAdding,
        isAdded = isAdded,
        release = this,
    )
}

internal fun ReleaseSearch.toStatus(): SearchStatus {
    val sites = info?.providers.orEmpty()
    val finished = sites.count { !it.isRunning }
    val waiting = sites.filter { it.isRunning }.map { it.name }
    val failed = sites.count { it.state == SearchedProviderState.FAILED || it.state == SearchedProviderState.SKIPPED }
    val text = when {
        // It's only just starting.
        info == null || (isSearching && sites.isEmpty()) -> null

        isSearching && finished == 0 -> "Searching ${count(sites.size.toLong(), "site")}"

        isSearching -> "$finished of ${count(sites.size.toLong(), "site")} finished · Waiting for ${waiting.joinToString()}"

        sites.isEmpty() -> null

        failed == 0 -> "${count(sites.size.toLong(), "site")} searched"

        else -> "${sites.size - failed} of ${count(sites.size.toLong(), "site")} searched"
    }
    return SearchStatus(isSearching, text, sites.mapNotNull { it.failureText })
}

private val SearchedProvider.isRunning: Boolean get() = state == SearchedProviderState.RUNNING

private val SearchedProvider.failureText: String?
    get() = when (state) {
        SearchedProviderState.FAILED -> {
            "$name: ${problem.text}"
        }

        SearchedProviderState.SKIPPED -> {
            val pause = pausedUntil?.takeIf { it > Clock.System.now() }?.let { "Paused until ${it.toDayAndTime()}" }
            val reasons = listOfNotNull(problem?.text, pause)
            "$name: ${reasons.joinToString(" · ").ifEmpty { "The site can't be searched for this" }}"
        }

        else -> {
            null
        }
    }

/** Whether nothing could be searched, since no site is on. */
internal val ReleaseSearchInfo.hasNoSites: Boolean get() = !isRunning && providers.isEmpty()

internal val ReleaseSearchInfo.haveAllFailed: Boolean
    get() = !isRunning && providers.isNotEmpty() && providers.none { it.state == SearchedProviderState.DONE }
