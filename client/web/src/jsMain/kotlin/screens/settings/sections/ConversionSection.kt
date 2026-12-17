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

/** What the server converts, in advance and while somebody watches. */
@Composable
fun ConversionSection() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    SettingsSection(
        title = "Conversion",
        subtitle = "Devices that can't play a video as it is get a converted one. Prepared versions save the server that work.",
    ) {
        if (Permission.check(Permission.ManageCollection, permissions.orEmpty())) PreparedVersionOverview()
        if (canConfigure) {
            SettingsGroup("When and how much is prepared") { PreparedVersionSettings() }
            val settings = rememberServerSettings()
            LoadingState(settings.loaded, "The settings could not be loaded.")
            ServerSettingsGroup(settings, "Limits", "streaming.max_video_encodings", "downloads.max_gb")
            SettingsLink("Graphics hardware", "/settings/conversion/hardware", hint = "What it can convert, and what it is used for")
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

    LoadingState(loaded, "The prepared versions could not be loaded.")
    // The page from before is shown until the next one is there.
    val response = loaded.value ?: last ?: return
    LaunchedEffect(response) {
        // Everything on the last page can be gone.
        if (response === loaded.value && page > 0 && response.versions.isEmpty()) page--
    }
    val space = response.maxBytes?.let { " of ${it.fileSize()}" }.orEmpty()
    P { Text("${response.usedBytes.fileSize()}$space used. You can also prepare a single title on its page.") }
    response.waitingFor?.let { P { Text(it) } }
    UnwatchedOrder(response.qualities, isEnabled = !isChanging) { libraryId, quality ->
        change("The versions could not be ordered") { orderedMessage(client.preparedVersions.orderUnwatched(quality, libraryId)) }
    }
    SettingsSubheading("Prepared versions")
    SelectRow(
        label = "Show",
        description = "They are updated when their original changes",
        options = listOf(null to "All (${response.counts.values.sum()})") +
            PreparedVersionState.entries.map { it to "${it.label} (${response.counts[it.name] ?: 0})" },
        selected = state,
        isEnabled = true,
    ) {
        state = it
        page = 0
    }
    if (response.versions.isEmpty()) {
        P({ classes("as-setting-hint", "mt-3") }) { Text(if (state == null) "Nothing has been prepared yet" else "None") }
    }
    PreparedVersionList(
        versions = remember(response) { response.toModels() },
        isEnabled = !isChanging,
        onRetry = { version ->
            change("It could not be tried again") {
                client.preparedVersions.retry(version.id)
                null
            }
        },
        onDelete = { version ->
            change("The version could not be deleted") {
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
                if (window.confirm("${shown.deleteQuestion} The originals stay.")) {
                    change("The versions could not be deleted") {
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
    SettingsSubheading("Everything you haven't watched")
    SelectRow(
        label = "Library",
        description = "Only what is there now, not what is added later",
        options = libraries.map { it.id to it.name },
        selected = libraryId,
        isEnabled = isEnabled,
    ) { chosenLibrary = it }
    SelectRow(
        label = "Quality",
        description = "Smaller videos keep their size",
        options = qualities.map { it to it.label },
        selected = quality,
        isEnabled = isEnabled,
    ) { chosenQuality = it }
    Div({ classes("mt-3") }) {
        SettingsButton("Prepare", "Prepare everything unwatched", isEnabled) { onOrder(libraryId, quality) }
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
                toaster.show("The setting could not be saved", ToastLevel.Error)
            } finally {
                isSaving = false
            }
            loaded.load()
        }
    }

    LoadingState(loaded, "The settings could not be loaded.")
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
    Row(START_HOUR, "Convert from", "In the time of the server. Choose the same hour twice for all day.", hours)
    Row(END_HOUR, "Convert until", "What isn't finished then continues the next time.", hours)
    Row(
        key = MAX_GB,
        label = "Space",
        description = "Nothing more is converted when it is used up",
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
        PreparedVersionState.QUEUED -> "Cancel everything that is queued?"
        PreparedVersionState.READY -> "Delete all versions that are ready?"
        PreparedVersionState.FAILED -> "Forget everything that failed?"
        PreparedVersionState.UNNEEDED -> "Forget everything that isn't needed?"
    }
