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
import anystream.components.CardLink
import anystream.components.activity.BiIcon
import anystream.presentation.releases.DownloadSetupModel
import anystream.screens.settings.settingsAddress
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private val SITES_ADDRESS = settingsAddress("downloads", "downloads.sites")

/** What downloads need, with a check mark for everything that is done. */
@Composable
internal fun DownloadSetup(model: DownloadSetupModel) {
    Section({
        classes("as-download-setup")
        attr("aria-label", "Set up downloads")
    }) {
        H2 { Text("Set up downloads") }
        SetupStep(
            title = "Download client",
            text = "Install qBittorrent for torrents or SABnzbd for Usenet, and add it here.",
            address = settingsAddress("downloads", "downloads.clients"),
            isDone = model.hasClient,
        )
        SetupStep("Search sites", "Turn on the sites that are searched for releases.", SITES_ADDRESS, model.hasSites)
        SetupStep(
            title = "File names",
            text = "Choose how files are named, so downloads are added to your libraries.",
            address = settingsAddress("downloads", "downloads.names"),
            isDone = model.hasFileNames,
        )
    }
}

/** @param isDone null when it isn't known. */
@Composable
private fun SetupStep(
    title: String,
    text: String,
    address: String,
    isDone: Boolean?,
) {
    CardLink(address, {
        classes("as-setting-row")
        if (isDone == true) classes("is-done")
    }) {
        BiIcon(if (isDone == true) "bi-check-circle-fill" else "bi-circle")
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) {
                Text(title)
                if (isDone == true) Span({ classes("visually-hidden") }) { Text(", done") }
            }
            if (isDone != true) Div({ classes("as-setting-hint") }) { Text(text) }
        }
        BiIcon("bi-chevron-right", listOf("as-row-chevron"))
    }
}

@Composable
internal fun SiteSettingsLink() {
    CardLink(SITES_ADDRESS, { classes("as-btn-primary") }) { Text("Choose sites") }
}
