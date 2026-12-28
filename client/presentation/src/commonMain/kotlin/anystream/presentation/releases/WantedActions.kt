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
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.ChooseFileBody
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import anystream.models.api.WantedVersion
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.acquisitionExplanation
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

/** What a person can do about a wanted movie. */
enum class WantedAction(
    val label: String,
) {
    /** The suggested release. */
    DOWNLOAD("Download"),
    REJECT("Not this release"),
    DOWNLOAD_AGAIN("Download again"),

    /** Needs [WantedActions.chooseFile] with one of the files. */
    CHOOSE_FILE("Choose a file"),
    SEARCH("Search now"),

    /** Before it's available, so it should be asked for first. */
    SEARCH_EARLY("Search now"),

    /** Opens the releases of the movie. */
    SHOW_RELEASES("Show releases"),
    STOP_MONITORING("Stop monitoring"),
    MONITOR("Monitor"),
}

/** The most useful one first. */
val WantedStatus.actions: List<WantedAction>
    get() = when (state) {
        WantedState.SUGGESTED, WantedState.WAITING -> {
            listOf(WantedAction.DOWNLOAD, WantedAction.REJECT).filter { suggestion != null } +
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
 * Does what a person chose for wanted movies.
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

    val feedback: ServerFeedback get() = ServerFeedback(message, onShown = { message = null }, isError = hasFailed)

    /** @param title for the answer. */
    fun run(
        action: WantedAction,
        key: WantedKey,
        title: String,
        status: WantedStatus,
    ) = start(key) {
        val suggestion = status.suggestion
        when (action) {
            WantedAction.DOWNLOAD -> {
                if (suggestion == null) return@start null
                client.acquisitions.downloadSuggestion(suggestion.searchId)
                "$title is being downloaded"
            }

            WantedAction.REJECT -> {
                if (suggestion == null) return@start null
                client.acquisitions.rejectSuggestion(suggestion.searchId)
                "This release isn't suggested for $title again"
            }

            WantedAction.SEARCH -> {
                search(key, title)
            }

            WantedAction.SEARCH_EARLY -> {
                search(key, title, ignoresDate = true)
            }

            // It was in the library already, so it has been released.
            WantedAction.DOWNLOAD_AGAIN -> {
                search(key, title, ignoresDate = true, downloadsAgain = true)
            }

            WantedAction.MONITOR, WantedAction.STOP_MONITORING -> {
                client.changeMonitoring(key.metadataId, action == WantedAction.MONITOR) { it.id == key.versionId }
                if (action == WantedAction.MONITOR) "$title is monitored" else "$title is no longer monitored"
            }

            WantedAction.CHOOSE_FILE, WantedAction.SHOW_RELEASES -> {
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
        key: WantedKey,
        file: MediaLinkId,
    ) = start(key) {
        client.acquisitions.chooseFile(key.metadataId, ChooseFileBody(key.versionId, file))
        "File chosen"
    }

    private fun start(
        key: WantedKey,
        action: suspend () -> String?,
    ) {
        if (key in busy) return
        busy += key
        scope.startToFinish {
            try {
                val result = action()
                hasFailed = false
                message = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                hasFailed = true
                message = e.acquisitionExplanation()
            }
            try {
                onDone()
            } finally {
                busy -= key
            }
        }
    }

    private suspend fun search(
        key: WantedKey,
        title: String,
        ignoresDate: Boolean = false,
        downloadsAgain: Boolean = false,
    ): String {
        val answer = client.acquisitions.searchWanted(SearchWantedBody(listOf(key), ignoresDate, downloadsAgain))
        val reason = answer.leftOut.firstOrNull()
        if (reason != null) return "$title isn't searched: ${reason.text}"
        // Only as long as the page is shown.
        scope.launch { followSearch(key, title) }
        return "Searching for $title. The best release will be downloaded if there is one."
    }

    /** Nobody would learn otherwise that nothing was found. */
    private suspend fun followSearch(
        key: WantedKey,
        title: String,
    ) {
        repeat(SEARCH_CHECKS) {
            delay(SEARCH_CHECK_INTERVAL)
            val status = try {
                client.acquisitions
                    .getWanted(key.metadataId)
                    ?.versions
                    ?.find { it.id == key.versionId }
                    ?.status
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // The next time.
                return@repeat
            }
            if (status == null) return
            if (status.isSearching && !status.isUnanswered && status.state != WantedState.DOWNLOADING) return@repeat
            hasFailed = status.isUnanswered
            message = status.describeSearch(title)
            return onDone()
        }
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

/** Of a movie. When it has several versions, the others stay as they are. */
private suspend fun AnyStreamClient.changeMonitoring(
    id: MetadataId,
    isMonitored: Boolean,
    isChanged: (WantedVersion) -> Boolean,
) {
    val wanted = acquisitions.getWanted(id)
    if (wanted == null || wanted.versions.size < 2 || wanted.versions.none(isChanged)) {
        acquisitions.updateMonitoring(UpdateMonitoringBody(listOf(id), isMonitored))
    } else {
        val versions = wanted.versions.map { if (isChanged(it)) it.monitored(isMonitored) else it }
        acquisitions.updateWanted(id, wanted.with(versions))
    }
}

/** Of the movie that [download] is for, or only of its version when there are several. */
suspend fun AnyStreamClient.stopMonitoring(download: AcquisitionInfo) {
    val movie = download.metadataId ?: return
    changeMonitoring(movie, isMonitored = false) { it.id == download.versionId }
}
