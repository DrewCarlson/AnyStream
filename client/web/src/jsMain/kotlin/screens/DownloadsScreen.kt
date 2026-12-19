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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import anystream.LocalAnyStreamClient
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.PageHeader
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.models.Permission
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.formatBytes
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import qbittorrent.models.Torrent
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 5.seconds

/** What the torrent client of the server downloads. */
@Composable
fun DownloadsScreen() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val downloads = rememberLoaded(REFRESH_INTERVAL) { client.torrents.getTorrents() }

    fun change(
        failure: String,
        request: suspend () -> Unit,
    ) {
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show(failure, ToastLevel.Error)
            }
            downloads.load()
        }
    }

    Div({ classes("as-downloads-page") }) {
        PageHeader("Downloads")
        Div({ classes("as-downloads") }) {
            val torrents = downloads.value
            val retry: () -> Unit = { scope.launch { downloads.load() } }
            when {
                torrents == null && downloads.hasFailed -> {
                    ErrorState(
                        "The downloads could not be loaded",
                        "The server can't be reached, or no torrent client is set up on it.",
                        retry,
                    )
                }

                torrents == null -> {
                    LoadingText()
                }

                torrents.isEmpty() -> {
                    EmptyState("bi-download", "No downloads", "What the torrent client of your server downloads appears here.")
                }

                else -> {
                    if (downloads.hasFailed) ErrorBar("The downloads could not be updated.", retry)
                    DownloadSummary(torrents)
                    val groups = torrents.groupBy { it.status.group }
                    DownloadGroup.entries.forEach { group ->
                        val shown = groups[group] ?: return@forEach
                        SettingsGroup(group.label) {
                            Ul({ classes("list-unstyled") }) {
                                shown.forEach { torrent ->
                                    key(torrent.hash) {
                                        DownloadRow(
                                            torrent = torrent,
                                            onPause = {
                                                change("The download could not be paused") {
                                                    client.torrents.pauseTorrent(torrent.hash)
                                                }
                                            },
                                            onResume = {
                                                change("The download could not be resumed") {
                                                    client.torrents.resumeTorrent(torrent.hash)
                                                }
                                            },
                                            onRemove = {
                                                change("The download could not be removed") {
                                                    client.torrents.deleteTorrent(torrent.hash)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How fast it is, and the free space for those who may know it. */
@Composable
private fun DownloadSummary(torrents: List<Torrent>) {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canSeeStorage = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val freeBytes by produceState<Long?>(null, canSeeStorage) {
        if (!canSeeStorage) return@produceState
        value = try {
            client.admin
                .getServerStats()
                .storage.availableBytes
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }
    val speed = torrents.sumOf { it.dlspeed }
    val summary = listOfNotNull(
        if (speed > 0) "Downloading at ${formatBytes(speed)}/s" else "Nothing is downloading right now",
        freeBytes?.takeIf { it > 0 }?.let { "${formatBytes(it)} free on the server" },
    )
    P({ classes("as-setting-hint", "mb-4") }) { Text(summary.joinToString(" · ")) }
}

@Composable
private fun DownloadRow(
    torrent: Torrent,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
) {
    val status = torrent.status
    val percent = (torrent.progress.toDouble() * 100).coerceIn(0.0, 100.0)
    val isUnfinished = status.group == DownloadGroup.ACTIVE || status.group == DownloadGroup.WAITING
    val isPaused = torrent.state == Torrent.State.STOPPED_DL
    Li({ classes("as-setting-row", "as-download") }) {
        BiIcon(status.icon)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(torrent.name) }
            val details = listOfNotNull(
                status.label,
                "${percent.roundToInt()}%".takeIf { isUnfinished && percent > 0 },
                formatBytes(torrent.size),
                "${formatBytes(torrent.dlspeed)}/s".takeIf { torrent.dlspeed > 0 },
                formatTimeLeft(torrent.eta).takeIf { torrent.dlspeed > 0 },
                torrent.category.ifBlank { null },
            )
            Div({ classes(if (status.group == DownloadGroup.PROBLEM) "as-setting-problem" else "as-setting-hint") }) {
                Text(details.joinToString(" · "))
            }
            if (isUnfinished && percent > 0) {
                Div({
                    classes("as-download-progress")
                    attr("aria-hidden", "true")
                }) { Div({ style { width(percent.percent) } }) }
            }
        }
        if (isPaused || torrent.state == Torrent.State.QUEUED_DL) {
            IconButton("bi-play-fill", "Resume ${torrent.name}") { onResume() }
        } else if (isUnfinished && torrent.state != Torrent.State.MOVING) {
            IconButton("bi-pause-fill", "Pause ${torrent.name}") { onPause() }
        }
        IconButton("bi-x-lg", "Remove ${torrent.name}") {
            val question = "Remove \"${torrent.name}\" from the downloads? What was downloaded so far stays on the server."
            if (window.confirm(question)) onRemove()
        }
    }
}

private enum class DownloadGroup(
    val label: String,
) {
    PROBLEM("Needs attention"),
    ACTIVE("Downloading"),
    WAITING("Waiting"),
    COMPLETE("Finished"),
}

private class DownloadStatus(
    val group: DownloadGroup,
    val label: String,
    val icon: String,
)

private val Torrent.status: DownloadStatus
    get() = when (state) {
        Torrent.State.DOWNLOADING,
        Torrent.State.FORCED_DL,
        -> DownloadStatus(DownloadGroup.ACTIVE, "Downloading", "bi-arrow-down-circle")

        Torrent.State.CHECKING_DL,
        Torrent.State.CHECKING_RESUME_DATA,
        -> DownloadStatus(DownloadGroup.ACTIVE, "Checking files", "bi-arrow-repeat")

        Torrent.State.META_DL,
        Torrent.State.FORCED_META_DL,
        Torrent.State.STALLED_DL,
        -> DownloadStatus(DownloadGroup.ACTIVE, "Looking for sources", "bi-search")

        Torrent.State.MOVING -> DownloadStatus(DownloadGroup.ACTIVE, "Moving files", "bi-folder-symlink")

        Torrent.State.QUEUED_DL -> DownloadStatus(DownloadGroup.WAITING, "Queued", "bi-clock")

        Torrent.State.STOPPED_DL -> DownloadStatus(DownloadGroup.WAITING, "Paused", "bi-pause-circle")

        Torrent.State.QUEUED_UP,
        Torrent.State.UPLOADING,
        Torrent.State.STOPPED_UP,
        Torrent.State.STALLED_UP,
        Torrent.State.FORCED_UP,
        Torrent.State.CHECKING_UP,
        -> DownloadStatus(DownloadGroup.COMPLETE, "Finished", "bi-check-circle")

        Torrent.State.ERROR -> DownloadStatus(DownloadGroup.PROBLEM, "Failed", "bi-exclamation-triangle")

        Torrent.State.MISSING_FILES -> DownloadStatus(DownloadGroup.PROBLEM, "Files are missing", "bi-exclamation-triangle")

        Torrent.State.UNKNOWN -> DownloadStatus(DownloadGroup.PROBLEM, "Unknown state", "bi-question-circle")
    }

/** Null when the torrent client can't tell. */
private fun formatTimeLeft(seconds: Long): String? {
    if (seconds !in 1..<8_640_000L) return null
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    return when {
        hours > 0 -> "$hours h $minutes min left"
        minutes > 0 -> "$minutes min left"
        else -> "$seconds s left"
    }
}
