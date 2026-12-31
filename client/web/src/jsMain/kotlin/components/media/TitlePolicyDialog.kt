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
package anystream.components.media

import androidx.compose.runtime.Composable
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.presentation.policies.TitlePolicyModel
import anystream.screens.settings.SettingsToggleRow
import anystream.screens.settings.sections.SelectRow
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

/** What a person can decide about a single title. Each change is saved at once. */
@Composable
internal fun TitlePolicyDialog(
    model: TitlePolicyModel,
    onClose: () -> Unit,
) {
    Dialog("Download options", onClose) {
        SelectRow(
            label = model.animeTitle,
            description = model.animeHelp,
            options = model.animeOptions.map { it.id to it.name },
            selected = model.animeOptions
                .find { it.isSelected }
                ?.id
                .orEmpty(),
            isEnabled = !model.isSaving,
        ) { id ->
            model.animeOptions
                .find { it.id == id }
                ?.onSelect
                ?.invoke()
        }
        SettingsToggleRow(
            label = model.ownFilesTitle,
            description = model.ownFilesHelp,
            checked = model.replacesOwnFiles,
            isEnabled = !model.isSaving,
            onCheckedChange = model.onReplaceOwnFiles,
        )
        model.error?.let { DialogError(it) }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text("Close") }
        }
    }
}
