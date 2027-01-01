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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AcquisitionsException
import anystream.client.api.ReleaseFileChoiceException
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ChooseFileBody
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WANTED_SEARCH_COUNT_MAX
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import anystream.models.api.WantedVersion
import anystream.presentation.account.count
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.neededEpisodes
import anystream.presentation.server.text
import anystream.presentation.settings.pages.startToFinish
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val SEARCH_CHECK_INTERVAL = 2.seconds

/** A search takes less, unless many others are waiting. */
private const val SEARCH_CHECKS = 45

/** What a person can do about a wanted movie, or about episodes. */
enum class WantedAction(
    val label: String,
) {
    /** The suggested release. */
    DOWNLOAD("Download"),
    REJECT("Not this release"),

    /** Opens everything that is known about it. */
    SHOW_SUGGESTION("Release details"),
    DOWNLOAD_AGAIN("Download again"),

    /** Needs [WantedActions.chooseFile] with one of the files. */
    CHOOSE_FILE("Choose a file"),

    /** So that the server doesn't replace it. */
    KEEP_FILE("Keep this file"),
    SEARCH("Search now"),

    /** Before it's available, so it should be asked for first. */
    SEARCH_EARLY("Search now"),

    /** Opens the releases of the title. */
    SHOW_RELEASES("Show releases"),
    STOP_MONITORING("Stop monitoring"),
    MONITOR("Monitor"),
}

/** What something is done with. */
class WantedTarget(
    /** The movie or episode in one version or several of them, or a whole season or show. */
    val keys: List<WantedKey>,
    /** For the answer. */
    val title: String,
    /** Null for a movie. */
    val part: ShowPart? = null,
    /** How many episodes a season has that can be searched, null when nobody has counted them. */
    val episodeCount: Int? = null,
) {
    /** Stands for all of them. */
    val key: WantedKey get() = keys.first()

    internal val isGroup: Boolean get() = part != null && part.episodeIds.size != 1
}

/** One episode, a season without [episodeIds], or a whole show without either. */
data class ShowPart(
    val showId: MetadataId,
    val season: Int? = null,
    val episodeIds: Set<MetadataId> = emptySet(),
)

/**
 * The same for an episode, whose show is monitored.
 *
 * @param file the present one.
 * @param hasSeveralVersions each of them can have another file then, which are changed in their list.
 */
fun WantedStatus.episodeActions(
    file: MediaLinkId?,
    hasSeveralVersions: Boolean,
): List<WantedAction> =
    when (state) {
        WantedState.NOT_MONITORED -> {
            listOf(WantedAction.SEARCH, WantedAction.SHOW_RELEASES, WantedAction.MONITOR)
        }

        WantedState.COMPLETE, WantedState.UPGRADE_POSSIBLE -> {
            listOf(WantedAction.KEEP_FILE).filter { file != null && !keepsFile && !hasSeveralVersions } + actions
        }

        else -> {
            actions.filter { it != WantedAction.CHOOSE_FILE || !hasSeveralVersions }
        }
    }

/** The most useful one first. */
val WantedStatus.actions: List<WantedAction>
    get() = when (state) {
        WantedState.SUGGESTED, WantedState.WAITING -> {
            listOf(WantedAction.DOWNLOAD, WantedAction.REJECT, WantedAction.SHOW_SUGGESTION).filter { suggestion != null } +
                listOf(WantedAction.SHOW_RELEASES, WantedAction.STOP_MONITORING)
        }

        WantedState.FILE_GONE -> {
            listOf(WantedAction.DOWNLOAD_AGAIN, WantedAction.STOP_MONITORING)
        }

        WantedState.FILE_UNCLEAR -> {
            listOf(WantedAction.CHOOSE_FILE, WantedAction.STOP_MONITORING)
        }

        WantedState.NOT_RELEASED, WantedState.NO_DATE -> {
            // Something is there already, so a person should look at it.
            val first = if (earlyReleaseAt != null) {
                listOf(WantedAction.SHOW_RELEASES, WantedAction.SEARCH_EARLY)
            } else {
                listOf(WantedAction.SEARCH_EARLY, WantedAction.SHOW_RELEASES)
            }
            first + WantedAction.STOP_MONITORING
        }

        WantedState.MISSING, WantedState.UPGRADE_POSSIBLE -> {
            listOf(WantedAction.SEARCH, WantedAction.SHOW_RELEASES, WantedAction.STOP_MONITORING)
        }

        WantedState.NOT_MONITORED -> {
            listOf(WantedAction.MONITOR)
        }

        WantedState.COMPLETE, WantedState.DOWNLOADING, WantedState.NEEDS_ATTENTION -> {
            listOf(WantedAction.STOP_MONITORING)
        }

        WantedState.MANAGED_ELSEWHERE, null -> {
            emptyList()
        }
    }

/**
 * Does what a person chose for wanted movies and episodes.
 *
 * @param onDone loads again what is shown.
 */
class WantedActions internal constructor(
    private val client: AnyStreamClient,
    private val scope: CoroutineScope,
    private val onDone: suspend () -> Unit,
) {
    /** Those that something is done with at the moment. */
    var busy by mutableStateOf(emptySet<WantedKey>())
        private set
    private var message by mutableStateOf<String?>(null)
    private var hasFailed by mutableStateOf(false)

    /** Several can be waiting, one after the other. */
    private var fileChoices by mutableStateOf(emptyList<Pair<WantedKey, ReleaseFileChoiceModel>>())

    /** Asked before a suggestion is downloaded. */
    val fileChoice: ReleaseFileChoiceModel? get() = fileChoices.firstOrNull()?.second

    val feedback: ServerFeedback get() = ServerFeedback(message, onShown = { message = null }, isError = hasFailed)

    fun run(
        action: WantedAction,
        target: WantedTarget,
        status: WantedStatus,
    ) = run(action, target, status, fileId = null)

    private fun run(
        action: WantedAction,
        target: WantedTarget,
        status: WantedStatus,
        fileId: String?,
    ): Unit =
        start(target.key) {
            val title = target.title
            val suggestion = status.suggestion
            when (action) {
                WantedAction.DOWNLOAD -> {
                    if (suggestion == null) return@start null
                    try {
                        client.acquisitions.downloadSuggestion(suggestion.searchId, fileId)
                        "$title is being downloaded"
                    } catch (e: ReleaseFileChoiceException) {
                        val choice = e.choice.toModel(
                            title,
                            onChoose = { run(action, target, status, it) },
                        ) { forgetFileChoice(target.key) }
                        fileChoices += target.key to choice
                        null
                    }
                }

                WantedAction.REJECT -> {
                    if (suggestion == null) return@start null
                    client.acquisitions.rejectSuggestion(suggestion.searchId)
                    "This release isn't suggested for $title again"
                }

                WantedAction.SEARCH -> {
                    search(target)
                }

                WantedAction.SEARCH_EARLY -> {
                    search(target, ignoresDate = true)
                }

                // It was in the library already, so it has been released.
                WantedAction.DOWNLOAD_AGAIN -> {
                    search(target, ignoresDate = true, downloadsAgain = true)
                }

                WantedAction.MONITOR, WantedAction.STOP_MONITORING -> {
                    client.changeMonitoring(target, action == WantedAction.MONITOR)
                    if (action == WantedAction.MONITOR) "$title is monitored" else "$title is no longer monitored"
                }

                WantedAction.CHOOSE_FILE, WantedAction.KEEP_FILE, WantedAction.SHOW_SUGGESTION, WantedAction.SHOW_RELEASES -> {
                    null
                }
            }
        }

    /** A movie that may not have a version yet. */
    fun monitor(
        id: MetadataId,
        title: String,
    ) = start(WantedKey(WantedVersionId(""), id)) {
        client.acquisitions.updateMonitoring(UpdateMonitoringBody(listOf(id), isMonitored = true))
        "$title is monitored"
    }

    fun chooseFile(
        target: WantedTarget,
        file: MediaLinkId,
    ) = start(target.key) {
        val key = target.key
        val itemId = key.metadataId.takeIf { target.part != null }
        val refused = client.acquisitions.chooseFile(target.part?.showId ?: key.metadataId, ChooseFileBody(key.versionId, file, itemId))
        if (refused.isEmpty()) return@start "File chosen"
        throw FileInUse(refused.joinToString { "S${it.season} E${it.number}" })
    }

    /** That sites have another show of the same name doesn't matter anymore. */
    internal fun acceptName(
        key: WantedKey,
        title: String,
    ) = start(key) {
        client.acquisitions.setNamesake(key.metadataId, hasNamesake = false)
        "The releases are used for $title"
    }

    /** The file has other episodes, which would be without one. */
    private class FileInUse(
        val episodes: String,
    ) : Exception()

    private fun forgetFileChoice(key: WantedKey) {
        fileChoices = fileChoices.filter { it.first != key }
    }

    private fun start(
        key: WantedKey,
        action: suspend () -> String?,
    ) {
        if (key in busy) return
        busy += key
        forgetFileChoice(key)
        scope.startToFinish {
            try {
                val result = action()
                hasFailed = false
                message = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                hasFailed = true
                message = if (e is FileInUse) "Not chosen, as the file belongs to ${e.episodes}" else e.acquisitionExplanation()
            }
            try {
                // Nothing has changed while a file is chosen.
                if (fileChoices.none { it.first == key }) onDone()
            } finally {
                busy -= key
            }
        }
    }

    private suspend fun search(
        target: WantedTarget,
        ignoresDate: Boolean = false,
        downloadsAgain: Boolean = false,
    ): String {
        val title = target.title
        val leftOut = target.keys.toSearches().flatMap { keys ->
            client.acquisitions.searchWanted(SearchWantedBody(keys, ignoresDate, downloadsAgain, target.isGroup)).leftOut
        }
        val reason = leftOut.firstOrNull()
        val skipped = leftOut.map { it.item }.toSet()
        val searched = target.keys.filterNot { it in skipped }
        if (target.isGroup && (reason == null || leftOut.size < (target.episodeCount ?: Int.MAX_VALUE))) {
            // The others are searched, and there is no single end to wait for.
            val exception = reason?.let { " ${count(leftOut.size.toLong(), "episode")} left out: ${it.text}." }.orEmpty()
            return "Searching for $title. Good releases will be downloaded.$exception"
        }
        // For a season or show, the answer names its episodes instead of the key that was asked for.
        if (reason != null && (target.isGroup || searched.isEmpty())) return "$title isn't searched: ${reason.text}"
        // Only as long as the page is shown.
        scope.launch { followSearch(target, searched) }
        return "Searching for $title. The best release will be downloaded if there is one."
    }

    /** Nobody would learn otherwise that nothing was found. */
    private suspend fun followSearch(
        target: WantedTarget,
        searched: List<WantedKey>,
    ) {
        val title = target.title
        var followed = searched
        repeat(SEARCH_CHECKS) {
            delay(SEARCH_CHECK_INTERVAL)
            val found = try {
                followed.mapNotNull { key -> findStatus(target, key)?.let { key to it } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // The next time.
                return@repeat
            }
            if (found.isEmpty()) return
            followed = found.map { it.first }
            val statuses = found.map { it.second }
            val downloading = statuses.find { it.state == WantedState.DOWNLOADING }
            if (downloading == null && statuses.any { it.isSearching && !it.isUnanswered }) return@repeat
            // One message has to do for all versions.
            val status = downloading ?: statuses.minBy { it.searchRank(title) }
            hasFailed = status.isUnanswered
            message = status.describeSearch(title)
            return onDone()
        }
    }

    private suspend fun findStatus(
        target: WantedTarget,
        key: WantedKey,
    ): WantedStatus? {
        val part = target.part
        return if (part == null) {
            client.acquisitions
                .getWanted(key.metadataId)
                ?.versions
                ?.find { it.id == key.versionId }
                ?.status
        } else {
            client.acquisitions
                .getWantedEpisodes(part.showId, key.versionId, season = part.season)
                .items
                .find { it.id == key.metadataId }
                ?.status
        }
    }

    /** The most useful one is the lowest. */
    private fun WantedStatus.searchRank(title: String): Int =
        when {
            isUnanswered -> 1
            state == WantedState.SUGGESTED || state == WantedState.WAITING -> 0
            describeSearch(title) != null -> 2
            else -> 3
        }

    private fun WantedStatus.describeSearch(title: String): String? =
        when {
            isUnanswered -> "The sites couldn't be reached. AnyStream searches for $title again later."
            state == WantedState.DOWNLOADING -> "$title is being downloaded"
            state == WantedState.SUGGESTED || state == WantedState.WAITING -> "A release was found for $title"
            state == WantedState.MISSING || state == WantedState.UPGRADE_POSSIBLE -> "No suitable release was found for $title"
            state == WantedState.NOT_RELEASED || state == WantedState.NO_DATE -> "No suitable release was found for $title"
            else -> null
        }
}

/** A single one counts as named by a person, which also brings back a deleted episode, so none is left alone at the end. */
private fun List<WantedKey>.toSearches(): List<List<WantedKey>> =
    if (size > WANTED_SEARCH_COUNT_MAX && size % WANTED_SEARCH_COUNT_MAX == 1) {
        dropLast(2).chunked(WANTED_SEARCH_COUNT_MAX) + listOf(takeLast(2))
    } else {
        chunked(WANTED_SEARCH_COUNT_MAX)
    }

/** Seasons and episodes are the same for all versions. */
private suspend fun AnyStreamClient.changeMonitoring(
    target: WantedTarget,
    isMonitored: Boolean,
) {
    val part = target.part
    val season = part?.season
    if (part == null || season == null) {
        changeMonitoring(target.key.metadataId, isMonitored, target.keys.map { it.versionId }.toSet())
    } else {
        val seasons = setOf(season).takeIf { part.episodeIds.isEmpty() }.orEmpty()
        acquisitions.updateEpisodes(part.showId, UpdateEpisodesBody(seasons, part.episodeIds, isMonitored))
    }
}

/**
 * Of a movie or show. When it has several versions, the others stay as they are.
 *
 * @param versionIds empty for all of it, as older servers don't tell the versions apart.
 */
private suspend fun AnyStreamClient.changeMonitoring(
    id: MetadataId,
    isMonitored: Boolean,
    versionIds: Set<WantedVersionId>,
) {
    fun isChanged(version: WantedVersion) = version.id in versionIds
    val wanted = acquisitions.getWanted(id)
    val present = wanted?.versions.orEmpty().mapNotNull { it.id }
    if (versionIds.isNotEmpty() && present.isNotEmpty() && present.none { it in versionIds }) {
        // It was removed meanwhile, and the other versions stay as they are.
        if (isMonitored) throw AcquisitionsException(AcquisitionProblem.TITLE_NOT_FOUND)
        return
    }
    if (wanted == null || wanted.versions.size < 2 || wanted.versions.none(::isChanged)) {
        acquisitions.updateMonitoring(UpdateMonitoringBody(listOf(id), isMonitored))
    } else {
        val versions = wanted.versions.map { if (isChanged(it)) it.monitored(isMonitored) else it }
        acquisitions.updateWanted(id, wanted.with(versions))
    }
}

/** Of the episodes that [download] is for, or of its movie. Of several versions of that, only the one of the download. */
suspend fun AnyStreamClient.stopMonitoring(download: AcquisitionInfo) {
    val title = download.metadataId ?: return
    val episodes = download.neededEpisodes.map { it.metadataId }.toSet()
    if (episodes.isEmpty()) {
        changeMonitoring(title, isMonitored = false, setOfNotNull(download.versionId))
    } else {
        acquisitions.updateEpisodes(title, UpdateEpisodesBody(episodeIds = episodes, isMonitored = false))
    }
}
