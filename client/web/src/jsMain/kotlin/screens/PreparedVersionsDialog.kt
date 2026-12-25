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
import androidx.compose.runtime.key
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.media.MediaIcon
import anystream.components.media.MediaLoading
import anystream.presentation.prepared.PreparedVersionModel
import anystream.presentation.prepared.PreparedVersionsModel
import anystream.screens.settings.sections.SelectRow
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.SettingsRow
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** Shows what is converted in advance for a title, and orders more. */
@Composable
internal fun PreparedVersionsDialog(model: PreparedVersionsModel) {
    Dialog("Create optimized versions", model.onDismiss) {
        P({ classes("as-media-muted") }) {
            Text("Transcode videos ahead of time so the server doesn't have to do it during playback.")
        }
        if (model.targets.size > 1) {
            SelectRow(
                label = "Episodes",
                description = null,
                options = model.targets.map { it to it.name },
                selected = model.target,
                isEnabled = true,
                onSelect = model.onSelectTarget,
            )
        }
        val versions = model.versions
        val failure = model.failure
        when {
            failure != null -> {
                DialogError(failure)
            }

            versions == null -> {
                MediaLoading("Loading versions")
            }

            else -> {
                H3 { Text("Add a version") }
                model.qualities.forEach { quality ->
                    Button({
                        classes("as-playlist-choice")
                        onClick { model.onOrder(quality) }
                    }) {
                        Span { Text(quality.label) }
                        MediaIcon("plus-lg")
                    }
                }
                // Always there, as screen readers only announce changes of its text.
                Div({ attr("role", "status") }) { Text(model.message.orEmpty()) }
                if (versions.isNotEmpty()) {
                    H3 { Text("Versions") }
                    model.waitingFor?.let { P({ classes("as-media-muted") }) { Text(it) } }
                    PreparedVersionList(versions, isEnabled = true, onRetry = model.onRetry, onDelete = model.onDelete)
                    if (model.moreCount > 0) P({ classes("as-media-muted") }) { Text("And ${model.moreCount} more") }
                }
            }
        }
        Div({ classes("as-dialog-actions") }) { SettingsButton("Close", onClick = model.onDismiss) }
    }
}

@Composable
internal fun PreparedVersionList(
    versions: List<PreparedVersionModel>,
    isEnabled: Boolean,
    onRetry: (PreparedVersionModel) -> Unit,
    onDelete: (PreparedVersionModel) -> Unit,
) {
    Ul({
        classes("list-unstyled", "mb-3")
        attr("aria-label", "Optimized versions")
    }) {
        versions.forEach { version ->
            key(version.id) {
                val name = "${version.name}, ${version.quality}"
                SettingsRow(version.name, listOf("${version.quality} · ${version.state}"), version.problem) {
                    if (version.canRetry) SettingsButton("Try again", "Try again: $name", isEnabled) { onRetry(version) }
                    if (version.isQueued) {
                        SettingsButton("Cancel", "Cancel $name", isEnabled) { onDelete(version) }
                    } else {
                        SettingsButton("Delete", "Delete $name", isEnabled, isDangerous = true) {
                            if (window.confirm("Delete $name? The original file stays.")) onDelete(version)
                        }
                    }
                }
            }
        }
    }
}
