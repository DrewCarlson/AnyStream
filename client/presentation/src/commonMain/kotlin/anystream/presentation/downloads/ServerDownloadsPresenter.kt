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
package anystream.presentation.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import anystream.client.AnyStreamClient
import anystream.client.api.ServerDownloadsException
import anystream.models.Permission
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.server.DownloadControl
import anystream.presentation.server.ServerActions
import anystream.presentation.server.ServerDownloadGroup
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.control
import anystream.presentation.server.formatTimeLeft
import anystream.presentation.server.group
import anystream.presentation.server.needsChange
import anystream.presentation.server.percentDone
import anystream.presentation.server.rememberServerContent
import anystream.presentation.server.stateLabel
import anystream.presentation.server.title
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 3.seconds

data class ServerDownloadsProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    /** Leads to the settings for downloads. */
    val onSettingsClicked: () -> Unit = {},
    /** How many requests somebody has to look at. */
    val waitingRequests: Int = 0,
    /** Leads to the requests of all users. */
    val onRequestsClicked: () -> Unit = {},
)

/** What the server downloads, in the order of [ServerDownloadGroup]. */
data class ServerDownloadsScreenModel(
    /** Null until they are loaded. */
    val downloads: List<ServerDownloadItem>? = null,
    /** What was added to the programs elsewhere, in the same order. */
    val others: List<ServerDownloadItem> = emptyList(),
    /** Of the programs that download, a sentence for each that doesn't work. */
    val problems: List<String> = emptyList(),
    val hasFailed: Boolean = false,
    val feedback: ServerFeedback = ServerFeedback(),
    /** Null for those who can't change them. */
    val onSettingsClicked: (() -> Unit)? = null,
    /** How many requests somebody has to look at, for the row that leads to them. */
    val waitingRequests: Int = 0,
    val onRequestsClicked: () -> Unit = {},
    val onRetry: () -> Unit = {},
) : ScreenModel

data class ServerDownloadItem(
    val id: String,
    val name: String,
    val group: ServerDownloadGroup,
    /** Like "0.9 of 1.4 GB · 12 min left". */
    val detail: String,
    /** What went wrong, in the words of the program. */
    val problem: String? = null,
    /** Null when there is nothing to show. */
    val progress: Float? = null,
    val control: DownloadControl? = null,
    val onControl: () -> Unit = {},
    /** What is downloaded already stays on the disk. */
    val onRemove: () -> Unit = {},
)

/** Only for those who manage downloads. */
@SingleIn(AppScope::class)
@Inject
class ServerDownloadsPresenter(
    private val client: AnyStreamClient,
) : Presenter<ServerDownloadsProps, ServerDownloadsScreenModel> {
    @Composable
    override fun model(props: ServerDownloadsProps): ServerDownloadsScreenModel {
        val scope = rememberCoroutineScope()
        val actions = remember { ServerActions(scope) }
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val content = props.lastLoaded.rememberServerContent {
            try {
                client.serverDownloads.getDownloads()
            } catch (e: ServerDownloadsException) {
                if (e.problem == ClientDownloadsProblem.NOT_CONFIGURED) ClientDownloadsResponse() else throw e
            }
        }
        LaunchedEffect(content) {
            while (true) {
                // Asking again after a refused login can lock the server out.
                if (content.value?.mustWait != true) content.load()
                delay(REFRESH_INTERVAL)
            }
        }

        fun change(
            failure: String,
            request: suspend () -> Unit,
        ) = actions.run(failure) {
            try {
                request()
            } finally {
                content.load()
            }
            null
        }

        fun toItem(download: ClientDownloadInfo): ServerDownloadItem {
            val control = download.control
            return download.toItem().copy(
                onControl = {
                    when (control) {
                        DownloadControl.PAUSE -> change("Couldn't pause the download. Try again.") {
                            client.serverDownloads.pause(download.clientId, download.id)
                        }

                        DownloadControl.RESUME -> change("Couldn't resume the download. Try again.") {
                            client.serverDownloads.resume(download.clientId, download.id)
                        }

                        null -> Unit
                    }
                },
                onRemove = {
                    change("Couldn't remove the download. Try again.") {
                        client.serverDownloads.remove(download.clientId, download.id, withFiles = false)
                    }
                },
            )
        }

        val loaded = content.value
        val (own, others) = loaded?.downloads?.partition { it.isOfServer } ?: (null to null)
        return ServerDownloadsScreenModel(
            downloads = own?.sortedBy { it.group }?.map(::toItem),
            others = others.orEmpty().sortedBy { it.group }.map(::toItem),
            problems = when {
                loaded == null -> emptyList()
                loaded.clients.isEmpty() -> listOf(ClientDownloadsProblem.NOT_CONFIGURED.title())
                else -> loaded.clients.filterNot { it.isWorking }.map { it.problem.title(it.name) }
            },
            hasFailed = content.hasFailed,
            feedback = actions.feedback,
            onSettingsClicked = props.onSettingsClicked.takeIf {
                Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
            },
            waitingRequests = props.waitingRequests,
            onRequestsClicked = props.onRequestsClicked,
            onRetry = { scope.launch { content.load() } },
        )
    }
}

private val ClientDownloadsResponse.mustWait: Boolean
    get() = clients.isNotEmpty() && clients.all { it.problem?.needsChange == true }

/** Without anything that can be done. */
internal fun ClientDownloadInfo.toItem(): ServerDownloadItem {
    val percent = percentDone
    val size = sizeBytes.takeIf { it > 0 }?.let { size ->
        if (percent == null) formatBytes(size) else shareOf((percent / 100).toFloat(), size)
    }
    val isDownloading = state == ClientDownloadState.DOWNLOADING
    return ServerDownloadItem(
        id = "$clientId $id",
        name = name,
        group = group,
        detail = listOfNotNull(
            // The heading and the bar say it otherwise.
            stateLabel.takeUnless { isDownloading },
            size,
            secondsLeft?.takeIf { isDownloading }?.let(::formatTimeLeft),
        ).joinToString(" · "),
        problem = message.takeIf { group == ServerDownloadGroup.PROBLEM },
        progress = percent?.let { (it / 100).toFloat() },
        control = control,
    )
}
