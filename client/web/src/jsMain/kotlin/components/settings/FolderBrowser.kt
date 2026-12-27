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
package anystream.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.LibraryApiClient
import anystream.components.ErrorBar
import anystream.components.TextSkeleton
import anystream.components.activity.BiIcon
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

private val SEPARATORS = charArrayOf('/', '\\')

/** Where a [FolderBrowser] is, so that the buttons of its dialog know it. */
@Stable
internal class FolderBrowserState(
    private val present: String?,
) {
    /** Null for the drives and the folders of the libraries, where it starts without a folder. */
    var path: String? by mutableStateOf(present?.let(::findParent))
        private set

    /** Null while they are loaded. */
    var folders: List<String>? by mutableStateOf(null)
        private set
    var problem: String? by mutableStateOf(null)
        private set

    /** Those who may choose a folder but not look at them type its path. */
    var isTyped by mutableStateOf(false)
        private set
    var attempt by mutableIntStateOf(0)
        private set

    /** What "Use this folder" uses, null when there is nothing to use. */
    val chosen: String? get() = path?.trim()?.takeIf { it.isNotEmpty() && (isTyped || problem == null) }

    fun open(path: String?) {
        this.path = path
        folders = null
        problem = null
    }

    fun type(path: String) {
        this.path = path
    }

    fun retry() {
        problem = null
        attempt += 1
    }

    suspend fun load(client: LibraryApiClient) {
        if (isTyped) return
        val wanted = path
        try {
            val answer = client.listFiles(wanted, showFiles = false)
            folders = answer?.folders.orEmpty()
            if (answer == null) problem = CANT_READ
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val status = (e as? AnyStreamClientException)?.response?.status
            when (status) {
                HttpStatusCode.Forbidden -> {
                    isTyped = true
                    path = present
                }

                null -> {
                    problem = "Can't reach the server. Check your connection."
                }

                else -> {
                    problem = CANT_READ
                }
            }
        }
    }

    private companion object {
        const val CANT_READ = "The server can't read this folder."
    }
}

/** @param present the folder that is used now or was used last. Others are often next to it. */
@Composable
internal fun rememberFolderBrowserState(present: String?): FolderBrowserState =
    remember { FolderBrowserState(present?.takeIf { it.isNotBlank() }) }

/** The folders of the server. What is open is what will be used, so nothing has to be typed or marked. */
@Composable
internal fun FolderBrowser(state: FolderBrowserState) {
    val library = LocalAnyStreamClient.current.library
    var element by remember { mutableStateOf<HTMLElement?>(null) }
    var hasMoved by remember { mutableStateOf(false) }

    fun open(path: String?) {
        hasMoved = true
        state.open(path)
    }
    LaunchedEffect(state.path.takeUnless { state.isTyped }, state.attempt) { state.load(library) }
    // The button that was pressed is gone with the old list.
    LaunchedEffect(state.folders, state.problem) {
        if (hasMoved && state.folders != null) element?.focusInPlace()
    }
    if (state.isTyped) return PathInput(state)
    val path = state.path
    Div({ classes("as-folder-browser") }) {
        Div({ classes("as-folder-path") }) {
            BiIcon("bi-folder2-open")
            B { Text(path ?: "Folders of the server") }
        }
        Div({
            classes("as-options")
            attr("role", "group")
            attr("aria-label", if (path == null) "Folders of the server" else "Folders in $path")
            tabIndex(-1)
            ref {
                element = it
                onDispose { element = null }
            }
        }) {
            if (path != null && path != "/") {
                FolderButton("One folder up", "bi-arrow-up", isInside = false) { open(findParent(path)) }
            }
            val folders = state.folders
            val problem = state.problem
            when {
                problem != null -> ErrorBar(problem, onRetry = state::retry)

                folders == null -> Div({
                    classes("as-loading")
                    attr("role", "status")
                    attr("aria-label", "Loading")
                }) { TextSkeleton() }

                folders.isEmpty() -> P({ classes("as-setting-hint", "as-option") }) { Text("No folders in here") }

                else -> folders.forEach { folder ->
                    // Libraries can be anywhere, so their names alone don't tell which is which.
                    FolderButton(if (path == null) folder else findName(folder), "bi-folder", isInside = true) { open(folder) }
                }
            }
        }
    }
}

@Composable
private fun FolderButton(
    name: String,
    icon: String,
    isInside: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-option")
        attr("type", "button")
        onClick { onClick() }
    }) {
        BiIcon(icon)
        Span({ classes("as-setting-text") }) { Text(name) }
        if (isInside) BiIcon("bi-chevron-right", listOf("as-row-chevron"))
    }
}

@Composable
private fun PathInput(state: FolderBrowserState) {
    var field by remember { mutableStateOf<HTMLElement?>(null) }
    // The list that had the focus is gone.
    LaunchedEffect(field) { field?.focus() }
    Input(InputType.Text) {
        classes("form-control")
        value(state.path.orEmpty())
        placeholder("/media")
        attr("aria-label", "Folder on the server")
        attr("autocomplete", "off")
        attr("autocapitalize", "none")
        attr("spellcheck", "false")
        ref {
            field = it
            onDispose { field = null }
        }
        onInput { state.type(it.value) }
    }
}

/** Null for a drive. */
internal fun findParent(path: String): String? {
    val trimmed = path.trimEnd(*SEPARATORS)
    val end = trimmed.lastIndexOfAny(SEPARATORS)
    return when {
        end < 0 -> null

        end == 0 -> "/"

        // C:\ needs its separator, C: is the folder that the server was started in.
        trimmed[end - 1] == ':' -> trimmed.take(end + 1)

        else -> trimmed.take(end)
    }
}

private fun findName(path: String): String =
    path
        .trimEnd(*SEPARATORS)
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .ifEmpty { path }
