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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.UserId
import anystream.models.api.ImportCount
import anystream.models.api.ImportRequest
import anystream.models.api.ImportServer
import anystream.models.api.ImportServerType
import anystream.models.api.ImportSource
import anystream.models.api.ImportStatus
import anystream.models.api.ImportedUser
import anystream.models.api.ManagedUser
import anystream.models.api.UnmatchedTitle
import anystream.screens.settings.SettingsSubheading
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.AutoComplete
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoComplete
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration.Companion.seconds

private val POLL_INTERVAL = 1.seconds

/** Takes over what users did on a Plex or Jellyfin server. */
@Composable
internal fun ImportContent() {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val status = rememberLoaded { client.serverImport.getStatus() }
    var source by remember { mutableStateOf(ImportSource(ImportServerType.PLEX, "", "")) }
    var server by remember { mutableStateOf<ImportServer?>(null) }
    var users by remember { mutableStateOf(emptyList<ManagedUser>()) }
    val assigned = remember { mutableStateMapOf<String, UserId>() }
    var isBusy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val isRunning = status.value?.isRunning == true

    LaunchedEffect(isRunning) {
        while (isRunning) {
            delay(POLL_INTERVAL)
            status.load()
        }
    }

    fun request(
        failure: String,
        block: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        problem = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val isExplained = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.UnprocessableEntity
                problem = e.message?.takeIf { isExplained && it.isNotBlank() } ?: failure
            } finally {
                isBusy = false
            }
        }
    }

    fun connect() =
        request("Couldn't connect to the server. Check the address and try again.") {
            val connected = client.serverImport.connect(source)
            users = client.user.getManagedUsers()
            assigned.clear()
            connected.users.forEach { remote ->
                // With more than one, only a person knows who it is.
                val same = users.filter { it.nameToCompare.equals(remote.name, ignoreCase = true) }.singleOrNull()
                if (same != null) assigned[remote.id] = same.user.id
            }
            server = connected
        }

    fun start(isPreview: Boolean) =
        request("Couldn't start the import. Try again.") {
            val isStarted = client.serverImport.start(ImportRequest(source, assigned.toMap(), isPreview))
            if (!isStarted) problem = "Another import is already running."
            status.load()
        }

    SourceForm(
        source = source,
        isEnabled = !isBusy && !isRunning,
        onChange = { change ->
            val changed = change(source)
            val isOther = changed.type != source.type || changed.address != source.address
            // The token gives full access to the connected server, so another one must not get it by accident.
            source = if (server != null && isOther) ImportSource(changed.type, changed.address, "") else changed
            server = null
        },
        onConnect = ::connect,
    )
    server?.let { connected ->
        Assignment(connected, users, assigned, isEnabled = !isBusy && !isRunning) { remoteId, userId ->
            if (userId == null) {
                assigned.remove(remoteId)
            } else {
                assigned[remoteId] = userId
            }
        }
        Div({
            classes("d-flex", "flex-wrap", "mt-3")
            style { gap(12.px) }
        }) {
            val canStart = !isBusy && !isRunning && assigned.isNotEmpty()
            SettingsButton("Preview", isEnabled = canStart) { start(isPreview = true) }
            SettingsButton("Import", isEnabled = canStart) { start(isPreview = false) }
        }
    }
    problem?.let { FormMessage(it, isError = true) }
    if (status.hasFailed) FormMessage("Couldn't load the import status.", isError = true)
    status.value?.let { current ->
        Result(current) {
            request("Couldn't cancel the import. Try again.") {
                client.serverImport.cancel()
                status.load()
            }
        }
    }
}

@Composable
private fun SourceForm(
    source: ImportSource,
    isEnabled: Boolean,
    onChange: ((ImportSource) -> ImportSource) -> Unit,
    onConnect: () -> Unit,
) {
    Form(attrs = {
        onSubmit {
            it.preventDefault()
            onConnect()
        }
    }) {
        SelectRow(
            label = "Server",
            description = "It must be running and reachable from this server",
            options = ImportServerType.entries.map { it to it.label },
            selected = source.type,
            isEnabled = isEnabled,
        ) { type -> onChange { ImportSource(type, it.address, it.token) } }
        Label(attrs = { classes("d-block", "my-3") }) {
            Text("Address")
            Input(InputType.Text) {
                value(source.address)
                autoComplete(AutoComplete.off)
                placeholder(if (source.type == ImportServerType.PLEX) "http://192.168.1.10:32400" else "http://192.168.1.10:8096")
                classes("form-control", "mt-1")
                if (!isEnabled) disabled()
                onInput { event -> onChange { ImportSource(it.type, event.value, it.token) } }
            }
        }
        PasswordField(
            label = if (source.type == ImportServerType.PLEX) "Owner's token" else "API key",
            value = source.token,
            autoComplete = AutoComplete.off,
            isVisible = false,
        ) { token -> if (isEnabled) onChange { ImportSource(it.type, it.address, token) } }
        P({ classes("text-secondary", "small") }) { Text("Only used for the import and never stored.") }
        Button({
            type(ButtonType.Submit)
            classes("as-btn-primary")
            if (!isEnabled || source.address.isBlank() || source.token.isBlank()) disabled()
        }) { Text("Connect") }
    }
}

@Composable
private fun Assignment(
    server: ImportServer,
    users: List<ManagedUser>,
    assigned: Map<String, UserId>,
    isEnabled: Boolean,
    onAssign: (remoteId: String, userId: UserId?) -> Unit,
) {
    SettingsSubheading(listOfNotNull(server.name, server.version).joinToString(" "))
    val (supported, others) = server.libraries.partition { it.isSupported }
    P { Text("Libraries: ${supported.joinToString { it.name }.ifEmpty { "none with movies or shows" }}") }
    if (others.isNotEmpty()) {
        P({ classes("text-secondary") }) { Text("Skipped because they have no movies or shows: ${others.joinToString { it.name }}") }
    }
    val options: List<Pair<UserId?, String>> = listOf(null to "Don't import") + users.map { it.user.id to it.user.displayName }
    server.users.forEach { remote ->
        key(remote.id) {
            SelectRow(
                label = remote.name,
                description = if (remote.hasEverything) "Everything" else "Watch history only",
                options = options,
                selected = assigned[remote.id],
                isEnabled = isEnabled,
            ) { onAssign(remote.id, it) }
        }
    }
}

@Composable
private fun Result(
    status: ImportStatus,
    onCancel: () -> Unit,
) {
    SettingsSubheading(if (status.isPreview) "Preview" else "Last import")
    P({ attr("role", "status") }) { Text(status.describe()) }
    if (status.isRunning) SettingsButton("Cancel", "Cancel the import", onClick = onCancel)
    status.problem?.let { FormMessage(it, isError = true) }
    Ul({
        classes("list-unstyled", "mb-3")
        attr("aria-label", "Imported users")
    }) {
        status.users.forEach { user -> SettingsRow(user.name, user.describe()) }
    }
    if (status.unmatchedCount > 0) Unmatched(status.unmatched, status.unmatchedCount)
}

@Composable
private fun Unmatched(
    titles: List<UnmatchedTitle>,
    count: Int,
) {
    SettingsSubheading("Not found in AnyStream: $count")
    P { Text("Add them to AnyStream, then import again. Nothing is imported twice.") }
    Ul({
        classes("list-unstyled", "mb-3")
        attr("aria-label", "Titles not found")
    }) {
        titles.forEach { title ->
            val episodes = title.episodes.takeIf { it > 0 }?.let { if (it == 1) "1 episode" else "$it episodes" }
            SettingsRow(title.title, listOfNotNull(episodes, title.fileName))
        }
    }
    if (titles.size < count) P { Text("And ${count - titles.size} more.") }
}

/** The username of a profile that can't sign in is only its id. */
private val ManagedUser.nameToCompare: String get() = if (user.isManaged) user.displayName else user.username

private fun ImportStatus.describe(): String =
    when {
        isRunning -> listOfNotNull(step ?: "Starting", total?.let { "$done of $it" }).joinToString(" · ")
        isCancelled -> if (isPreview) "Canceled" else "Canceled. Anything already imported is kept."
        problem != null -> "Stopped early"
        isPreview -> "Ready to import"
        else -> "Done"
    }

private fun ImportedUser.describe(): List<String> =
    listOf(
        watched.describe("Watched"),
        positions.describe("Positions"),
        watchlist.describe("Watchlist"),
        playlists.describe("Playlists"),
        ratings.describe("Ratings"),
    )

private fun ImportCount.describe(name: String): String = "$name: $new new" + if (unchanged > 0) ", $unchanged unchanged" else ""
