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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.ErrorBar
import anystream.components.IconButton
import anystream.models.MediaKind
import anystream.models.api.DownloadLibrary
import anystream.models.api.QualityProfileInfo
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.releases.VersionChoice
import anystream.presentation.releases.VersionForm
import anystream.presentation.releases.VersionFormModel
import anystream.presentation.releases.VersionFormPresenter
import anystream.presentation.releases.VersionFormProps
import anystream.presentation.releases.VersionSwitch
import anystream.presentation.releases.with
import anystream.presentation.server.acquisitionExplanation
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.jetbrains.compose.web.dom.Ul

/**
 * Where a title goes and in which quality. Fields with only one possible value aren't shown.
 *
 * @param onNotSearched see [VersionFormProps].
 */
@Composable
internal fun VersionDialog(
    heading: String,
    confirmLabel: String,
    form: VersionForm,
    onNotSearched: (String) -> Unit = {},
    onSaved: (WantedTitleInfo) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { VersionFormPresenter(client) }.model(VersionFormProps(form, onNotSearched, onSaved))
    Dialog(heading, onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                if (model.canSave) model.onSave()
            }
        }) {
            when {
                model.hasFailed -> ErrorBar("Couldn't load your libraries.", model.onRetry)
                model.hasNoLibrary -> DialogError("There's no library for ${if (form.kind == MediaKind.MOVIE) "movies" else "shows"} yet.")
                model.library == null -> LoadingText()
                else -> VersionFields(model)
            }
            model.error?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (!model.canSave) disabled()
                }) { Text(confirmLabel) }
            }
        }
    }
}

@Composable
private fun VersionFields(model: VersionFormModel) {
    ChoiceField("Library", model.library, !model.isSaving)
    ChoiceField("Quality", model.quality, !model.isSaving)
    ChoiceField(WHICH_EPISODES, model.episodes, !model.isSaving)
    model.seasons?.let { SeasonFields(it, !model.isSaving) }
    SwitchField("Monitor", model.monitor, !model.isSaving)
    model.missing?.let { MissingFields(it, !model.isSaving) }
    SwitchField("Search now", model.searchNow, !model.isSaving)
    if (model.searchNow?.isOn ==
        true
    ) {
        P({ classes("as-setting-hint", "mt-2", "mb-0") }) { Text("Downloads the best release that is found.") }
    }
    model.name?.let { name ->
        Label(null, { classes("as-dialog-field") }) {
            Text("Name")
            TextInput(name) {
                classes("form-control")
                placeholder(model.nameExample)
                attr("autocomplete", "off")
                if (model.isSaving) disabled()
                onInput { model.onNameChange(it.value) }
            }
        }
    }
    model.numbering?.let { NumberingField(it, !model.isSaving) }
}

@Composable
internal fun <T> ChoiceField(
    label: String,
    choice: VersionChoice<T>?,
    isEnabled: Boolean,
) {
    if (choice?.isShown == true) DialogSelect(label, choice.options, choice.selected, isEnabled, onSelect = choice.onSelect)
}

@Composable
private fun SwitchField(
    label: String,
    switch: VersionSwitch?,
    isEnabled: Boolean,
) {
    if (switch == null) return
    Label(null, { classes("as-dialog-check") }) {
        CheckboxInput(checked = switch.isOn) {
            classes("form-check-input")
            if (!isEnabled) disabled()
            onChange { switch.onChange(it.value) }
        }
        Text(label)
    }
}

/** All versions of a title that has several. */
@Composable
internal fun VersionsDialog(
    name: String,
    kind: MediaKind,
    wanted: WantedTitleInfo,
    onChanged: (WantedTitleInfo) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val libraries = rememberLoaded { client.acquisitions.getLibraries() }.value.orEmpty()
    val profiles = rememberLoaded { client.acquisitions.getQualityProfiles() }.value.orEmpty()
    var form by remember { mutableStateOf<VersionForm?>(null) }
    var toRemove by remember { mutableStateOf<WantedVersion?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var isRemoving by remember { mutableStateOf(false) }

    fun remove(version: WantedVersion) {
        if (isRemoving) return
        isRemoving = true
        error = null
        scope.launch {
            try {
                onChanged(client.acquisitions.updateWanted(wanted.metadataId, wanted.with(wanted.versions.filter { it.id != version.id })))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.acquisitionExplanation()
            } finally {
                isRemoving = false
                toRemove = null
            }
        }
    }
    Dialog("Versions of $name", onClose) {
        error?.let { DialogError(it) }
        Ul({ classes("list-unstyled") }) {
            wanted.versions.forEach { version ->
                key(version.id?.value) {
                    val label = version.name(libraries)
                    Li({ classes("as-setting-row", "as-download") }) {
                        Div({ classes("as-setting-text") }) {
                            Div({ classes("as-setting-label") }) { Text(label) }
                            Div({ classes("as-setting-hint") }) { Text(version.details(libraries, profiles).joinToString(" · ")) }
                        }
                        Div({ classes("as-setting-actions") }) {
                            IconButton("bi-pencil", "Edit $label", tooltip = "Edit") { form = VersionForm.Change(kind, wanted, version) }
                            if (wanted.versions.size > 1) {
                                IconButton("bi-trash", "Remove $label", tooltip = "Remove", isEnabled = !isRemoving) { toRemove = version }
                            }
                        }
                    }
                }
            }
        }
        Button({
            classes("as-btn-secondary", "mt-2")
            type(ButtonType.Button)
            onClick { form = VersionForm.NewVersion(kind, wanted) }
        }) { Text("Add version") }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text("Close") }
        }
        form?.let { shown ->
            key(shown) {
                VersionDialog(
                    heading = if (shown is VersionForm.Change) "Edit version" else "Add version",
                    confirmLabel = if (shown is VersionForm.Change) "Save" else "Add",
                    form = shown,
                    onSaved = {
                        form = null
                        onChanged(it)
                    },
                    onClose = { form = null },
                )
            }
        }
        toRemove?.let { version ->
            Dialog("Remove version?", onClose = { toRemove = null }) {
                P { Text(version.name(libraries)) }
                P({ classes("as-setting-hint") }) { Text("Its files stay in the library.") }
                Div({ classes("as-dialog-actions") }) {
                    CancelButton { toRemove = null }
                    Button({
                        classes("as-btn-primary")
                        type(ButtonType.Button)
                        if (isRemoving) disabled()
                        onClick { remove(version) }
                    }) { Text("Remove") }
                }
            }
        }
    }
}

private fun WantedVersion.libraryName(libraries: List<DownloadLibrary>): String? = libraries.find { it.id == libraryId }?.name

private fun WantedVersion.name(libraries: List<DownloadLibrary>): String = label ?: libraryName(libraries) ?: "Without a name"

private fun WantedVersion.details(
    libraries: List<DownloadLibrary>,
    profiles: List<QualityProfileInfo>,
): List<String> {
    val profile = profiles.find { it.id == qualityProfileId } ?: profiles.find { it.isDefault }
    return listOfNotNull(libraryName(libraries).takeIf { label != null }, profile?.name)
}
