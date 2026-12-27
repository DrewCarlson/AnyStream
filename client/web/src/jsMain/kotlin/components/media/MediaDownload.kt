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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.LocalToaster
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.presentation.server.text
import anystream.screens.AddDownloadDialog
import anystream.screens.DownloadHistoryDialog
import anystream.screens.DownloadTitle
import anystream.screens.showAdded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Duration.Companion.seconds

private val PROGRESS_INTERVAL = 15.seconds

/** What is downloaded for the title of the page at the moment. The episodes of a season have their own. */
internal val MediaLookupResponse.acquisition: TitleAcquisition?
    get() = when (val response = this) {
        is MovieResponse -> response.acquisition
        is TvShowResponse -> response.acquisition
        is EpisodeResponse -> response.acquisition
        is SeasonResponse -> null
    }

/** What users who manage downloads can do for a title. */
internal class TitleDownloads(
    /** Null when there is no download client, or no library for it. */
    val onAdd: (() -> Unit)?,
    /** Null as long as nothing was downloaded for it. */
    val onShowHistory: (() -> Unit)?,
) {
    /** @param isAddShown whether the page has a button for it. */
    fun menuItems(isAddShown: Boolean): List<ContextMenuItem> =
        listOfNotNull(
            onAdd?.takeIf { !isAddShown }?.let { ContextMenuItem.action("Add download", icon = "bi-download", onClick = it) },
            onShowHistory?.let { ContextMenuItem.action("Download history", icon = "bi-clock-history", onClick = it) },
        )
}

/** Shows the dialogs of the returned actions, and calls [onChanged] when the state of a download is different. */
@Composable
internal fun rememberTitleDownloads(
    details: MediaDetails,
    isActive: Boolean,
    onChanged: () -> Unit,
): TitleDownloads {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canDownload = Permission.check(Permission.ManageTorrents, permissions.orEmpty())
    val currentOnChanged by rememberUpdatedState(onChanged)
    LaunchedEffect(isActive) {
        while (isActive) {
            delay(PROGRESS_INTERVAL)
            currentOnChanged()
        }
    }
    val id = details.item.mediaId
    val kind = if (details.response is MovieResponse) MediaKind.MOVIE else MediaKind.TV
    var canAdd by remember(id) { mutableStateOf(false) }
    var hasHistory by remember(id) { mutableStateOf(false) }
    var changes by remember { mutableStateOf(0) }
    LaunchedEffect(client, canDownload) {
        if (!canDownload) return@LaunchedEffect
        // The first one only says that it listens.
        client.acquisitions.changes.drop(1).collect {
            changes++
            currentOnChanged()
        }
    }
    LaunchedEffect(id, canDownload) { canAdd = canDownload && client.canDownload(kind) }
    LaunchedEffect(id, canDownload, changes) {
        if (!canDownload) return@LaunchedEffect
        try {
            hasHistory = client.acquisitions
                .getHistory(id)
                .events
                .isNotEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Then there is no entry for it.
        }
    }
    var isAdding by remember(id) { mutableStateOf(false) }
    var isHistoryShown by remember(id) { mutableStateOf(false) }
    if (isAdding) {
        AddDownloadDialog(
            title = remember(id) { details.toDownloadTitle() },
            canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty()),
            onAdded = { added ->
                isAdding = false
                toaster.showAdded(added)
                currentOnChanged()
            },
            onClose = { isAdding = false },
        )
    }
    if (isHistoryShown) DownloadHistoryDialog(details.title, id) { isHistoryShown = false }
    return TitleDownloads(
        onAdd = { isAdding = true }.takeIf { canAdd },
        onShowHistory = { isHistoryShown = true }.takeIf { hasHistory },
    )
}

private suspend fun AnyStreamClient.canDownload(kind: MediaKind): Boolean =
    try {
        acquisitions.getLibraries().any { it.mediaKind == kind } && acquisitions.getQueue().clients.isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        false
    }

internal fun MediaDetails.toDownloadTitle(): DownloadTitle {
    val isPart = response is SeasonResponse || response is EpisodeResponse
    return DownloadTitle(
        kind = if (response is MovieResponse) MediaKind.MOVIE else MediaKind.TV,
        name = if (isPart) "${item.contentTitle} · $title" else title,
        metadataId = item.mediaId,
        // The links of a show aren't those of its episodes.
        hasFiles = libraryId != null || response.mediaLinks.any { it.canPlay() },
        libraryId = libraryId,
        rootId = rootId,
        isPart = isPart,
    )
}

/** How far the download of the title is. Says that there is nothing to play when there is neither one nor a file. */
@Composable
internal fun AvailabilityLine(
    acquisition: TitleAcquisition?,
    canPlay: Boolean,
) {
    val text = acquisition?.text(canPlay)
    if (acquisition == null || text == null) {
        if (!canPlay) P({ classes("as-media-availability") }) { Text("Nothing to play in your library") }
        return
    }
    Div({ classes("as-media-download") }) {
        P({
            classes("as-media-availability")
            attr("role", "status")
        }) {
            // Only those who manage downloads get its id, others can't open that page.
            if (acquisition.acquisitionId == null) Text(text) else CardLink("/downloads", { classes("as-download-link") }) { Text(text) }
        }
        val progress = acquisition.progress.takeIf { acquisition.state != AcquisitionState.NEEDS_ATTENTION }
        if (progress != null) {
            Div({
                classes("as-download-progress")
                attr("aria-hidden", "true")
            }) { Div({ style { width((progress * 100).percent) } }) }
        }
    }
}
