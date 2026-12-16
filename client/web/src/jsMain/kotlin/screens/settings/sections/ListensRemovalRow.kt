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
import anystream.LocalAnyStreamClient
import anystream.presentation.music.rememberListensRemoval
import kotlinx.browser.window
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
internal fun ListensRemovalRow() {
    val removal = rememberListensRemoval(LocalAnyStreamClient.current.musicListens)
    Div({
        classes("as-toggle-row", "d-flex", "align-items-center", "border-bottom")
        style { gap(16.px) }
    }) {
        Div({ classes("flex-grow-1") }) {
            Div({
                style {
                    fontSize(14.px)
                    fontWeight(500)
                }
            }) { Text("Listening history") }
            Div({
                attr("role", "status")
                style {
                    fontSize(12.px)
                    opacity(0.55)
                    marginTop(3.px)
                }
            }) { Text(removal.status) }
        }
        SettingsButton("Clear", "Clear listening history", isDangerous = true) {
            val question = "Clear your listening history? Recently and most played music starts from the beginning. This can't be undone."
            if (window.confirm(question)) removal.onRemove()
        }
    }
}
