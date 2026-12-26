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
package anystream.screens.settings.library

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.components.activity.BiIcon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

private const val ROOT_PATH = "/"

@Composable
fun LibraryFolderPicker(
    title: String = "Add folder to library",
    excluded: List<String> = emptyList(),
    onCancel: () -> Unit,
    onSelect: (String) -> Unit,
    options: @Composable () -> Unit = {},
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()

    var current by remember { mutableStateOf(ROOT_PATH) }
    var pathInput by remember { mutableStateOf(ROOT_PATH) }
    var selected by remember { mutableStateOf<String?>(null) }

    // Tree state: map path -> loaded children, and the set of expanded paths.
    val treeChildren = remember { mutableStateMapOf<String, List<String>>() }
    val expanded = remember { mutableStateSetOf(ROOT_PATH) }
    var list by remember { mutableStateOf<HTMLElement?>(null) }

    // Opening a folder that couldn't be loaded tries it again.
    suspend fun loadChildren(path: String) {
        if (path in treeChildren) return
        val response = runCatching { client.library.listFiles(path, showFiles = false) }.getOrNull() ?: return
        treeChildren[path] = response.folders
    }

    // Eagerly load root on mount.
    LaunchedEffect(Unit) { loadChildren(ROOT_PATH) }

    fun navigate(path: String) {
        current = path
        pathInput = path
        expanded += path
        scope.launch { loadChildren(path) }
    }

    LibraryModal(
        title = title,
        subtitle = "Browse folders on the server or enter a path.",
        width = 760,
        onClose = onCancel,
        icon = {
            Div({
                classes("as-modal-icon")
            }) { I({ classes("bi", "bi-folder2-open") }) }
        },
        footer = {
            SecondaryButton("Cancel") { onCancel() }
            val valid = selected?.let { it !in excluded } == true
            PrimaryButton("Add this folder", enabled = valid) {
                selected?.let(onSelect)
            }
        },
    ) {
        PathInputRow(
            value = pathInput,
            onChange = { pathInput = it },
            onSubmit = {
                selected = pathInput
                navigate(pathInput)
            },
        )
        BreadcrumbRow(current = current) { path -> navigate(path) }

        // Split pane: tree on the left, current folder contents on the right.
        Div({ classes("as-folder-picker-split", "border", "rounded-3") }) {
            Div({
                classes("as-folder-picker-tree")
                attr("role", "group")
                attr("aria-label", "All folders")
            }) {
                TreeBranch(
                    path = ROOT_PATH,
                    label = "root",
                    depth = 0,
                    treeChildren = treeChildren,
                    expanded = expanded,
                    selected = selected,
                    current = current,
                    excluded = excluded,
                    loadChildren = { scope.launch { loadChildren(it) } },
                    onToggle = { path ->
                        if (path in expanded) expanded.remove(path) else expanded.add(path)
                        scope.launch { loadChildren(path) }
                    },
                    onSelect = { path ->
                        if (path !in excluded) {
                            selected = path
                            navigate(path)
                        }
                    },
                )
            }
            Div({
                classes("as-folder-picker-list")
                attr("role", "group")
                attr("aria-label", "Folders in ${labelFor(current)}")
                tabIndex(-1)
                ref {
                    list = it
                    onDispose { list = null }
                }
            }) {
                CurrentFolderList(
                    client = client,
                    current = current,
                    selected = selected,
                    excluded = excluded,
                    onSelect = { selected = it },
                    onEnter = { path ->
                        selected = path
                        navigate(path)
                        // The button that was pressed is gone with the old list.
                        list?.focus()
                    },
                )
            }
        }

        SelectionReadout(selected)
        options()
    }
}

@Composable
private fun TreeBranch(
    path: String,
    label: String,
    depth: Int,
    treeChildren: Map<String, List<String>>,
    expanded: Set<String>,
    selected: String?,
    current: String,
    excluded: List<String>,
    loadChildren: (String) -> Unit,
    onToggle: (String) -> Unit,
    onSelect: (String) -> Unit,
) {
    val isOpen = path in expanded
    val isSelected = selected == path
    val isCurrent = current == path
    val isExcluded = path in excluded
    val children = treeChildren[path]
    val hasChildren = children == null || children.isNotEmpty()

    LaunchedEffect(isOpen) {
        if (isOpen && children == null) loadChildren(path)
    }

    Div({
        classes("as-tree-row")
        if (isSelected) classes("selected")
        if (isCurrent && !isSelected) classes("current")
        if (isExcluded) classes("excluded")
        style { paddingLeft((10 + depth * 16).px) }
    }) {
        if (hasChildren) {
            Button({
                classes("as-tree-chevron")
                attr("type", "button")
                attr("aria-label", "Folders in $label")
                attr("aria-expanded", isOpen.toString())
                onClick { onToggle(path) }
            }) { BiIcon(if (isOpen) "bi-chevron-down" else "bi-chevron-right") }
        } else {
            Span({ classes("as-tree-chevron") })
        }
        FolderButton(
            label = label,
            icon = if (isOpen && hasChildren) "bi-folder2-open" else "bi-folder",
            isSelected = isSelected,
            isExcluded = isExcluded,
            onClick = { onSelect(path) },
        )
    }

    if (isOpen && children != null) {
        children.forEach { child ->
            TreeBranch(
                path = child,
                label = labelFor(child),
                depth = depth + 1,
                treeChildren = treeChildren,
                expanded = expanded,
                selected = selected,
                current = current,
                excluded = excluded,
                loadChildren = loadChildren,
                onToggle = onToggle,
                onSelect = onSelect,
            )
        }
    }
}

@Composable
private fun CurrentFolderList(
    client: AnyStreamClient,
    current: String,
    selected: String?,
    excluded: List<String>,
    onSelect: (String) -> Unit,
    onEnter: (String) -> Unit,
) {
    val loadState by produceState<ListState>(ListState.Loading, current) {
        value = ListState.Loading
        value = try {
            val response = client.library.listFiles(current, showFiles = false)
            if (response == null) {
                ListState.Error("No folder found at $current")
            } else {
                ListState.Ready(response.folders)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ListState.Error("Couldn't load this folder. Check the connection to the server and try again.")
        }
    }

    when (val state = loadState) {
        ListState.Loading -> {
            PlaceholderRow("Loading…")
        }

        is ListState.Error -> {
            PlaceholderRow(state.message)
        }

        is ListState.Ready -> {
            if (state.folders.isEmpty()) {
                PlaceholderRow("This folder is empty. You can still select it.")
            } else {
                state.folders.forEach { path ->
                    FolderRow(
                        path = path,
                        excluded = path in excluded,
                        selected = path == selected,
                        onClick = { onSelect(path) },
                        onEnter = { onEnter(path) },
                    )
                }
            }
        }
    }
}

private sealed interface ListState {
    data object Loading : ListState

    class Ready(
        val folders: List<String>,
    ) : ListState

    class Error(
        val message: String,
    ) : ListState
}

@Composable
private fun FolderRow(
    path: String,
    excluded: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onEnter: () -> Unit,
) {
    val label = remember(path) { labelFor(path) }
    Div({
        classes("as-folder-row")
        if (selected) classes("selected")
        if (excluded) classes("excluded")
        if (!excluded) onDoubleClick { onEnter() }
    }) {
        FolderButton(label, "bi-folder", isSelected = selected, isExcluded = excluded, onClick = onClick)
        if (!excluded) {
            Button({
                classes("as-folder-open")
                attr("type", "button")
                attr("aria-label", "Open $label")
                onClick { onEnter() }
            }) { BiIcon("bi-chevron-right") }
        }
    }
}

/** Selects a folder, unless the library already has it. */
@Composable
private fun FolderButton(
    label: String,
    icon: String,
    isSelected: Boolean,
    isExcluded: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-folder-name")
        attr("type", "button")
        attr("aria-pressed", isSelected.toString())
        if (isExcluded) disabled()
        onClick { onClick() }
    }) {
        BiIcon(icon, listOf("as-folder-row-icon"))
        Span({ classes("flex-grow-1", "text-truncate") }) { Text(label) }
        if (isExcluded) Span({ classes("as-chip-muted") }) { Text("In library") }
    }
}

@Composable
private fun PathInputRow(
    value: String,
    onChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Div({
        classes("as-path-row", "d-flex", "align-items-center", "border", "rounded-3")
        style {
            padding(10.px, 12.px)
            marginBottom(14.px)
            backgroundColor(rgba(0, 0, 0, 0.3))
            gap(8.px)
        }
    }) {
        I({
            classes("bi", "bi-folder")
            style { opacity(0.55) }
        })
        Input(InputType.Text) {
            value(value)
            placeholder("/mnt/media/movies")
            attr("aria-label", "Folder path")
            classes("flex-grow-1", "as-path-input")
            onInput { onChange(it.value) }
            onKeyDown { if (it.key == "Enter") onSubmit() }
        }
        Span({ classes("as-kbd") }) { Text("↵ go") }
    }
}

@Composable
private fun BreadcrumbRow(
    current: String,
    onNavigate: (String) -> Unit,
) {
    val segments = remember(current) { breadcrumbSegments(current) }
    Div({
        classes("d-flex", "align-items-center", "rounded-3", "flex-wrap")
        style {
            padding(6.px, 10.px)
            marginBottom(12.px)
            backgroundColor(rgba(0, 0, 0, 0.2))
            gap(4.px)
            fontSize(12.px)
        }
    }) {
        segments.forEachIndexed { index, segment ->
            val active = segment.path == current
            Button({
                classes("as-breadcrumb")
                attr("type", "button")
                if (active) {
                    classes("active")
                    attr("aria-current", "true")
                }
                onClick { onNavigate(segment.path) }
            }) { Text(segment.label) }
            if (index < segments.size - 1) {
                I({
                    classes("bi", "bi-chevron-right")
                    style {
                        opacity(0.4)
                        fontSize(10.px)
                    }
                })
            }
        }
    }
}

@Composable
private fun PlaceholderRow(text: String) {
    Div({
        classes("text-center")
        style {
            padding(28.px)
            fontSize(13.px)
            opacity(0.55)
        }
    }) { Text(text) }
}

@Composable
private fun SelectionReadout(selected: String?) {
    Div({
        classes("d-flex", "align-items-center", "border", "rounded-3")
        style {
            marginTop(14.px)
            padding(10.px, 14.px)
            gap(10.px)
            backgroundColor(rgba(0, 0, 0, 0.25))
            minHeight(40.px)
        }
    }) {
        I({
            classes("bi", "bi-folder")
            style { opacity(if (selected != null) 1.0 else 0.4) }
        })
        Div({
            classes("flex-grow-1", "text-truncate")
            style {
                fontSize(13.px)
                fontFamily("var(--bs-font-monospace)")
                opacity(if (selected != null) 1.0 else 0.55)
            }
        }) {
            Text(selected ?: "No folder selected")
        }
    }
}

private data class Crumb(
    val label: String,
    val path: String,
)

private fun breadcrumbSegments(path: String): List<Crumb> {
    if (path == ROOT_PATH) return listOf(Crumb("root", ROOT_PATH))
    val parts = path.trim('/').split('/').filter { it.isNotBlank() }
    val crumbs = mutableListOf(Crumb("root", ROOT_PATH))
    val builder = StringBuilder()
    parts.forEach { part ->
        builder.append('/').append(part)
        crumbs += Crumb(part, builder.toString())
    }
    return crumbs
}

private fun labelFor(path: String): String {
    if (path == ROOT_PATH) return "root"
    return path.trimEnd('/').substringAfterLast('/').ifBlank { path }
}
