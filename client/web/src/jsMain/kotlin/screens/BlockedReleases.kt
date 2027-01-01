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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.ErrorBar
import anystream.presentation.releases.BlockedReleasesPresenter
import anystream.presentation.releases.BlockedReleasesProps
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.SettingsButton
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** Leads to the releases that aren't downloaded again. Nothing as long as there are none. */
@Composable
internal fun BlockedReleases() {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { BlockedReleasesPresenter(client) }.model(BlockedReleasesProps)
    var isOpen by remember { mutableStateOf(false) }
    val releases = model.releases.orEmpty()
    if (releases.isNotEmpty()) {
        Div({ classes("as-setting-row", "mb-2") }) {
            Div({ classes("as-setting-text") }) {
                Div({ classes("as-setting-label") }) { Text("Blocked releases") }
                Div({ classes("as-setting-hint") }) { Text("They failed or weren't wanted, so they aren't downloaded again.") }
            }
            SettingsButton("Show", "Show blocked releases") { isOpen = true }
        }
    } else if (model.releases == null && model.hasFailed && !isOpen) {
        ErrorBar("Couldn't load the blocked releases.", model.onRetry)
    }
    if (!isOpen) return
    Dialog("Blocked releases", onClose = { isOpen = false }) {
        when {
            model.releases == null -> LoadingText()
            releases.isEmpty() -> P({ classes("as-setting-hint") }) { Text("No releases are blocked.") }
        }
        model.error?.let { DialogError(it) }
        Ul({ classes("list-unstyled") }) {
            releases.forEach { release ->
                key(release.id) {
                    Li({ classes("as-setting-row", "as-download") }) {
                        Div({ classes("as-setting-text") }) {
                            Div({ classes("as-download-release", "is-main") }) { Text(release.name) }
                            Div({ classes("as-setting-hint") }) { Text(release.details.joinToString(" · ")) }
                        }
                        SettingsButton("Allow", "Allow ${release.name}", isEnabled = !release.isBusy, onClick = release.onAllow)
                    }
                }
            }
        }
        if (model.hasFailed) ErrorBar("Couldn't load all of them.", model.onRetry)
        if (model.hasMore && !model.hasFailed) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                if (model.isLoading) disabled()
                onClick { model.onLoadMore() }
            }) { Text("Show more") }
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { isOpen = false }
            }) { Text("Close") }
        }
    }
}
