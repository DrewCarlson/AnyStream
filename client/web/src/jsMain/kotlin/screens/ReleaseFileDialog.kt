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
import anystream.components.DialogFrame
import anystream.components.activity.BiIcon
import anystream.components.settings.FooterButton
import anystream.presentation.releases.ReleaseFileChoiceModel
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** For a release with several files. Pressing one downloads it. */
@Composable
internal fun ReleaseFileDialog(choice: ReleaseFileChoiceModel) {
    DialogFrame(choice.title, choice.onDismiss, attrs = { classes("as-form-dialog", "is-small", "as-file-choice") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                // Otherwise the first file gets the focus, and Enter would download it.
                H2({
                    tabIndex(-1)
                    attr("autofocus", "")
                }) { Text(choice.title) }
                P({ classes("as-setting-hint") }) { Text(choice.text) }
            }
            Div({ classes("as-form-body") }) {
                Ul({ classes("as-things") }) {
                    choice.files.forEach { file ->
                        key(file.id) {
                            Li({ classes("as-thing") }) {
                                Button({
                                    classes("as-thing-main")
                                    type(ButtonType.Button)
                                    onClick { file.onChoose() }
                                }) {
                                    Span({ classes("as-setting-text", "as-setting-label") }) { ReleaseName(file.name) }
                                    file.text?.let { Span({ classes("as-setting-value") }) { Text(it) } }
                                    BiIcon("bi-download")
                                }
                            }
                        }
                    }
                }
                choice.links.forEach { ReleaseSiteLink(it) }
            }
            Div({ classes("as-form-footer") }) { FooterButton("Cancel", onClick = choice.onDismiss) }
        }
    }
}
