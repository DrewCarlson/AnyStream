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
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DEFAULT_EPISODE_ORDER
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FoundRelease
import anystream.models.api.PresentFileInfo
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchedProvider
import anystream.models.api.SearchedProviderState
import anystream.presentation.account.count
import anystream.presentation.account.timeAgo
import anystream.presentation.downloads.formatBytes
import anystream.presentation.policies.ReleaseScoreModel
import anystream.presentation.policies.toModel
import anystream.presentation.server.languagesLabel
import anystream.presentation.server.languagesText
import anystream.presentation.server.text
import anystream.presentation.settings.things.toDayAndTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

internal const val UNKNOWN_QUALITY = "Unknown quality"

/** What can be done with a release. */
enum class ReleaseAction(
    val label: String,
) {
    DOWNLOAD("Download"),

    /** It takes the place of a file that the server wouldn't replace, so the person has to see that first. */
    REPLACE("Download and replace"),

    /** Although something speaks against it. */
    DOWNLOAD_ANYWAY("Download anyway"),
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
    /** Size, seeders or age, languages and sites. The languages are always there. */
    val details: List<String>,
    /** All of them, the first one is the most important. Empty for a release that suits. */
    val reasons: List<String>,
    /** What is good to know about the present files, although it doesn't speak against the release. */
    val hints: List<String> = emptyList(),
    /** Null when nobody can download it. */
    val action: ReleaseAction?,
    /** What happens to the files of the library. */
    val note: String?,
    /** The names of the files that are only replaced since the person wants it. */
    val replacedFiles: List<String> = emptyList(),
    /** Those that stay unless the person wants otherwise. */
    val keptFiles: List<String> = emptyList(),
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
    /** The team that made it, null when the name doesn't have one. */
    val group: String? = null,
    /** What to know at a glance, like "1080p WEB-DL", "French + English", "H.264", "5.1", "1.9 GB" and "84 seeders". */
    val labels: List<String> = emptyList(),
    /** Like "1337x, Nyaa", for rows that don't show the [details]. Null for older servers. */
    val sites: String? = null,
    /** How well it fits the policy, item by item. Null without a policy and for older servers. */
    val score: ReleaseScoreModel? = null,
    /** "Why this one" for the best release, in one sentence. Null for all others. */
    val explanation: String? = null,
) {
    val isSuitable: Boolean get() = reasons.isEmpty()

    /** Whether neither the present file nor another version is as good already. */
    val isBetter: Boolean get() = release.isBetter

    /** Whether its button is the main one. */
    val isAdvised: Boolean get() = isSuitable && isBetter

    /** For the first line of a row, above the complete [name]. */
    val heading: String get() = group ?: quality
}

/** What the person can do with the files of [ReleaseModel.keptFiles], and whether that replaces them. */
val KEPT_FILE_CHOICES = listOf("Keep" to false, "Replace, and keep in the recycle bin for 7 days" to true)

/** So that a line of a [ReleaseModel.name] can end after each of its words. */
fun releaseNameWords(name: String): List<String> = NAME_WORD.findAll(name).map { it.value }.toList()

private val NAME_WORD = Regex("[^._ ]*[._ ]+|[^._ ]+$")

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
    /** See [ReleaseSearchInfo.files]. */
    files: List<PresentFileInfo>? = null,
    now: Instant = Clock.System.now(),
    explanation: String? = null,
    /** Whether it's downloaded as the server would do it. Then a person decides about nothing else, but should know every notice. */
    isSuggested: Boolean = false,
): ReleaseModel {
    // Reasons that nobody can ignore say why there is no button, so they come first.
    val sorted = refusals.filterNot { it.isNotice }.sortedBy { it.reason?.canBeIgnored != false }
    val languageLabel = languagesLabel(languages)
    val languages = languagesText(languages).ifEmpty { "Language unknown" }
    val age = publishedAt?.let { ageText(now - it) }
    val seeding = seeders?.let { count(it.toLong(), "seeder") }
    val size = sizeBytes?.takeIf { it > 0 }?.let(::formatBytes)
    val sites = locations.map { it.providerName }.distinct()
    val siteNames = sites.joinToString().ifEmpty { null }
    val episodes = items.size.takeIf { it > 1 }?.let { "$it episodes" }
    val popularity = if (protocol == DownloadProtocol.USENET) age else seeding ?: age
    val fileNames = files.orEmpty().associate { it.id to it.name }
    val replacedFiles = filesToConfirm.mapNotNull { fileNames[it] }
    val hasSeveral = items.size > 1 || replacedFiles.size > 1
    // Older servers don't name the files.
    val isQuestion = filesToConfirm.isNotEmpty() || (files == null && !needsToKeepOthers && refusals.any { it.isAboutFile })
    return ReleaseModel(
        id = id,
        name = title,
        quality = quality ?: UNKNOWN_QUALITY,
        part = partInName(title),
        details = listOfNotNull(
            episodes,
            size,
            popularity,
            languages,
            siteNames,
        ),
        reasons = sorted.map { refusal ->
            // Newer servers have reasons that this version doesn't know.
            score?.refused?.takeIf { refusal.reason == null }?.let { "The policy doesn't allow $it" } ?: refusal.text
        },
        hints = refusals.filter { if (isSuggested) it.isNotice else it.reason in COMPARISONS }.map { it.text },
        action = when {
            !canDownload -> null
            isSuggested -> ReleaseAction.DOWNLOAD.takeIf { refusals.all { it.reason in LEFT_TO_PEOPLE } }
            sorted.isNotEmpty() -> ReleaseAction.DOWNLOAD_ANYWAY
            isQuestion -> ReleaseAction.REPLACE
            else -> ReleaseAction.DOWNLOAD
        },
        note = when {
            !canDownload -> null
            needsToKeepOthers -> if (hasSeveral) "It's added next to your present files." else "It's added next to your present file."
            replacesFiles && hasSeveral -> "It replaces your present files, which stay in the recycle bin for 7 days."
            replacesFiles -> "It replaces your present file, which stays in the recycle bin for 7 days."
            else -> null
        },
        replacedFiles = replacedFiles.takeIf { canDownload }.orEmpty(),
        keptFiles = keptFiles.mapNotNull { fileNames[it] }.takeIf { canDownload }.orEmpty(),
        warning = deletedEpisodeCount.takeIf { canDownload && it > 0 }?.let {
            "Also brings back ${count(it.toLong(), "deleted episode")}"
        },
        episodeChoices = episodeChoices.takeUnless { isSuggested }.orEmpty().map { choice ->
            val name = orderNames[choice.order] ?: if (choice.order == DEFAULT_EPISODE_ORDER) "Usual order" else "Another order"
            EpisodeChoiceModel(choice.order, "$name · ${count(choice.episodeIds.size.toLong(), "episode")}")
        },
        facts = listOfNotNull(
            episodes?.let { "Episodes" to "${items.size}" },
            size?.let { "Size" to it },
            seeders?.let { "Seeders" to listOfNotNull("$it", leechers?.let { "$it leechers" }).joinToString(" · ") },
            age?.let { "Published" to it.replaceFirstChar(Char::titlecaseChar) },
            grabs?.let { "Downloads" to "$it" },
            "Language" to languages,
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
        group = group,
        labels = (labels.ifEmpty { listOfNotNull(quality, languageLabel) } + listOfNotNull(size, popularity)).distinct(),
        sites = siteNames,
        score = score?.toModel(),
        explanation = explanation,
    )
}

/** Of a release for one movie or episode, others can also bring missing episodes. */
internal val FoundRelease.isBetter: Boolean get() = items.size > 1 || refusals.none { it.reason in NOT_ADVISED }

/** The present file, or another version of the title, is enough. */
private val NOT_ADVISED = setOf(RefusalReason.FILE_AS_GOOD, RefusalReason.FOR_OTHER_VERSION)

/** The server only downloads a suggestion with other refusals once they are gone. */
private val LEFT_TO_PEOPLE = setOf(RefusalReason.UNKNOWN_FOR_POLICY, RefusalReason.THANKS_NEEDED)

/** They say how a release compares to the present file, and differ between the releases. */
private val COMPARISONS =
    setOf(
        RefusalReason.FILE_AS_GOOD,
        RefusalReason.FILE_HAS_OTHER_EDITION,
        RefusalReason.CORRECTION_OF_OTHER_GROUP,
        RefusalReason.FOR_OTHER_VERSION,
    )

private val OTHER_NOTICES =
    setOf(
        RefusalReason.MANAGED_ELSEWHERE,
        RefusalReason.UNKNOWN_FOR_POLICY,
        RefusalReason.THANKS_NEEDED,
        RefusalReason.FOR_OTHER_VERSION,
    )

private val Refusal.isAboutFile: Boolean get() = isNotice && reason !in OTHER_NOTICES

/** What counts for all releases of a search, so that it's only said once. */
internal fun ReleaseSearchInfo.findNotices(): List<String> {
    val suitable = releases.filter { it.isSuitable }
    val reasons = suitable.flatMap { release -> release.refusals.mapNotNull { it.reason } }
    val asked = suitable.flatMap { it.filesToConfirm + it.keptFiles }.toSet()
    val ownCount = files?.count { it.isOwn && it.id in asked } ?: if (RefusalReason.FILE_NOT_BOUND in reasons) 1 else 0
    return listOfNotNull(
        when (ownCount) {
            0 -> null
            1 -> "This title has a file that the server didn't add. It's only replaced if you confirm it."
            else -> "This title has files that the server didn't add. They're only replaced if you confirm it."
        },
        "Another program manages this title.".takeIf { RefusalReason.MANAGED_ELSEWHERE in reasons },
    )
}

/**
 * What the person has seen and wants.
 *
 * @param replacesKept see [ReleaseModel.keptFiles].
 * @param files see [ReleaseSearchInfo.files].
 */
internal fun FoundRelease.toBody(
    files: List<PresentFileInfo>?,
    target: AcquisitionTarget? = null,
    episodeOrder: String? = null,
    requestIds: Set<Int> = emptySet(),
    replacesKept: Boolean = false,
) = DownloadReleaseBody(
    releaseId = id,
    target = target?.takeIf { needsToKeepOthers }?.keepingOthers(),
    ignoresRefusals = if (files == null) !isAccepted else !isSuitable,
    episodeOrder = episodeOrder,
    requestIds = requestIds,
    replacedFiles = (filesToConfirm + if (replacesKept) keptFiles else emptyList()).distinct().mapNotNull { id ->
        files?.find { it.id == id }
    },
)

internal fun AcquisitionTarget.keepingOthers() = AcquisitionTarget(metadataId, episodeIds, libraryId, versionId, keepsOthers = true)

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
