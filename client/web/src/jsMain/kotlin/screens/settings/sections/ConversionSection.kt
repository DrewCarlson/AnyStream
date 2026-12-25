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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.media.fileSize
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PreparedVersionsResponse
import anystream.presentation.prepared.orderedMessage
import anystream.presentation.prepared.toModels
import anystream.screens.PreparedVersionList
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsLink
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsSubheading
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 5.seconds
private const val PAGE_SIZE = 50
private const val START_HOUR = "prepared.start_hour"
private const val END_HOUR = "prepared.end_hour"
private const val MAX_GB = "prepared.max_gb"

/** What the server transcodes, in advance and during playback. */
@Composable
fun ConversionSection() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    SettingsSection(
        title = "Transcoding",
        subtitle = "The server transcodes videos your device can't play directly. Optimized versions are transcoded ahead of time.",
    ) {
        if (Permission.check(Permission.ManageCollection, permissions.orEmpty())) PreparedVersionOverview()
        if (canConfigure) {
            SettingsGroup("Optimization schedule") { PreparedVersionSettings() }
            val settings = rememberServerSettings()
            LoadingState(settings.loaded, "Couldn't load your settings.")
            ServerSettingsGroup(settings, "Limits", "streaming.max_video_encodings", "downloads.max_gb")
            SettingsLink("Hardware acceleration", "/settings/conversion/hardware", hint = "Your graphics cards and what they can transcode")
        }
    }
}

@Composable
private fun PreparedVersionOverview() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<PreparedVersionState?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var isChanging by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf<PreparedVersionsResponse?>(null) }
    val loaded = key(state, page) {
        val requestedState = state
        val offset = page * PAGE_SIZE
        rememberLoaded(REFRESH_INTERVAL) {
            client.preparedVersions.list(state = requestedState, offset = offset, limit = PAGE_SIZE).also { last = it }
        }
    }

    fun change(
        failure: String,
        request: suspend () -> String?,
    ) {
        if (isChanging) return
        isChanging = true
        scope.launch {
            try {
                request()?.let { toaster.show(it, ToastLevel.Success) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show(failure, ToastLevel.Error)
            } finally {
                isChanging = false
            }
            loaded.load()
        }
    }

    LoadingState(loaded, "Couldn't load your optimized versions.")
    // The page from before is shown until the next one is there.
    val response = loaded.value ?: last ?: return
    LaunchedEffect(response) {
        // Everything on the last page can be gone.
        if (response === loaded.value && page > 0 && response.versions.isEmpty()) page--
    }
    val space = response.maxBytes?.let { " of ${it.fileSize()}" }.orEmpty()
    P { Text("${response.usedBytes.fileSize()}$space used. You can also optimize a single title from its page.") }
    response.waitingFor?.let { P { Text(it) } }
    UnwatchedOrder(response.qualities, isEnabled = !isChanging) { libraryId, quality ->
        change("Couldn't add the versions. Try again.") { orderedMessage(client.preparedVersions.orderUnwatched(quality, libraryId)) }
    }
    SettingsSubheading("Optimized versions")
    SelectRow(
        label = "Show",
        description = "Versions update when the original file changes",
        options = listOf(null to "All (${response.counts.values.sum()})") +
            PreparedVersionState.entries.map { it to "${it.label} (${response.counts[it.name] ?: 0})" },
        selected = state,
        isEnabled = true,
    ) {
        state = it
        page = 0
    }
    if (response.versions.isEmpty()) {
        P({ classes("as-setting-hint", "mt-3") }) { Text(if (state == null) "No optimized versions" else "None") }
    }
    PreparedVersionList(
        versions = remember(response) { response.toModels() },
        isEnabled = !isChanging,
        onRetry = { version ->
            change("Couldn't retry the version. Try again.") {
                client.preparedVersions.retry(version.id)
                null
            }
        },
        onDelete = { version ->
            change("Couldn't delete the version. Try again.") {
                client.preparedVersions.delete(version.id)
                null
            }
        },
    )
    Div({
        classes("d-flex", "flex-wrap", "align-items-center")
        style { gap(12.px) }
    }) {
        if (page > 0) SettingsButton("Previous") { page-- }
        if ((page + 1) * PAGE_SIZE < response.total) SettingsButton("Next") { page++ }
        state?.takeIf { (response.counts[it.name] ?: 0) > 0 }?.let { shown ->
            val label = if (shown == PreparedVersionState.QUEUED) "Cancel all" else "Delete all"
            SettingsButton(label, isEnabled = !isChanging, isDangerous = true) {
                if (window.confirm("${shown.deleteQuestion} Your original files stay.")) {
                    change("Couldn't delete the versions. Try again.") {
                        client.preparedVersions.deleteAll(shown)
                        null
                    }
                }
            }
        }
    }
}

@Composable
private fun UnwatchedOrder(
    qualities: List<VideoQuality>,
    isEnabled: Boolean,
    onOrder: (LibraryId, VideoQuality) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val allLibraries by client.library.libraries.collectAsState()
    val libraries = allLibraries.filter { it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV }
    var chosenLibrary by remember { mutableStateOf<LibraryId?>(null) }
    var chosenQuality by remember { mutableStateOf<VideoQuality?>(null) }
    val libraryId = libraries.find { it.id == chosenLibrary }?.id ?: libraries.firstOrNull()?.id ?: return
    val quality = chosenQuality ?: qualities.find { it.bitrate <= 8_000_000 } ?: qualities.firstOrNull() ?: return
    SettingsSubheading("Optimize unwatched titles")
    SelectRow(
        label = "Library",
        description = "Titles you add later aren't included",
        options = libraries.map { it.id to it.name },
        selected = libraryId,
        isEnabled = isEnabled,
    ) { chosenLibrary = it }
    SelectRow(
        label = "Quality",
        description = "Videos below this quality keep their resolution",
        options = qualities.map { it to it.label },
        selected = quality,
        isEnabled = isEnabled,
    ) { chosenQuality = it }
    Div({ classes("mt-3") }) {
        SettingsButton("Optimize", "Optimize all unwatched titles", isEnabled) { onOrder(libraryId, quality) }
    }
}

@Composable
private fun PreparedVersionSettings() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    val loaded = rememberLoaded {
        listOf(START_HOUR, END_HOUR, MAX_GB).associateWith {
            client.settings
                .get(it)
                .value
                .trim('"')
        }
    }

    fun save(
        key: String,
        value: String,
    ) {
        if (isSaving) return
        isSaving = true
        scope.launch {
            try {
                client.settings.update(key, value)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't save the setting. Try again.", ToastLevel.Error)
            } finally {
                isSaving = false
            }
            loaded.load()
        }
    }

    LoadingState(loaded, "Couldn't load your settings.")
    val values = loaded.value ?: return
    val hours = (0..23).map { "$it" to "${it.toString().padStart(2, '0')}:00" }

    @Composable
    fun Row(
        key: String,
        label: String,
        description: String,
        options: List<Pair<String, String>>,
    ) {
        val value = values.getValue(key)
        SelectRow(label, description, withCurrent(options, value), value, isEnabled = !isSaving) { save(key, it) }
    }
    Row(START_HOUR, "Start at", "In the server's time zone. Choose the same start and end time to run all day.", hours)
    Row(END_HOUR, "Stop at", "Unfinished versions continue the next day.", hours)
    Row(
        key = MAX_GB,
        label = "Storage limit",
        description = "Optimization stops when it's full",
        options = listOf(25, 50, 100, 250, 500, 1000, 2000).map { "$it" to "$it GB" } + ("0" to "No limit"),
    )
}

private val PreparedVersionState.label: String
    get() = when (this) {
        PreparedVersionState.QUEUED -> "Queued"
        PreparedVersionState.READY -> "Ready"
        PreparedVersionState.FAILED -> "Failed"
        PreparedVersionState.UNNEEDED -> "Not needed"
    }

private val PreparedVersionState.deleteQuestion: String
    get() = when (this) {
        PreparedVersionState.QUEUED -> "Cancel all queued versions?"
        PreparedVersionState.READY -> "Delete all ready versions?"
        PreparedVersionState.FAILED -> "Remove all failed versions?"
        PreparedVersionState.UNNEEDED -> "Remove all versions that aren't needed?"
    }
