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
package anystream.ui.policies

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import anystream.presentation.policies.PolicyAssignmentModel
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.policies.PolicyRowModel
import anystream.ui.forms.BusyMark
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.PressSurface
import anystream.ui.forms.ReloadThings
import anystream.ui.forms.detailColor
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.pages.Chevron
import anystream.ui.settings.pages.OpenRow
import anystream.ui.settings.pages.RowText
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsWithKeys

private const val TITLE = "Policies"
private const val HELP = "A policy decides which release is downloaded, and when it is replaced by a better one."

/**
 * The policies and what they are used for, as groups on the page of the downloads.
 *
 * @param title until it is known whether the server has policies.
 * @param isFirst whether the focus of the page starts here.
 */
@Composable
internal fun PolicyGroups(
    slot: PolicySlot,
    title: String?,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        when (val model = slot.list) {
            PolicyListModel.Loading -> {
                SettingsGroup(title) { LoadingRows(count = 5) }
            }

            is PolicyListModel.Failed -> {
                if (!model.isForbidden) {
                    SettingsGroup(title) {
                        RetryMessage("Couldn't load the policies. Check your connection.", model.onRetry, isFirst = isFirst)
                    }
                }
            }

            PolicyListModel.Unsupported -> {}

            is PolicyListModel.Ready -> {
                ReadyGroups(model, isFirst)
            }
        }
    }
    slot.setup?.let { PolicySetupFrame(it, slot.onCloseSetup) }
}

@Composable
private fun ReadyGroups(
    model: PolicyListModel.Ready,
    isFirst: Boolean,
) {
    ReloadThings(model.onReload)
    val onSetUp = model.onSetUp

    @Composable
    fun SetupRow(isFirst: Boolean) {
        if (onSetUp == null) return
        val help = "A few questions fill in the policies for you.".takeIf { model.isSetupSuggested }
        OpenRow("Set up with questions", onSetUp, icon = Icons.Rounded.Checklist, detail = help, isFirst = isFirst)
    }
    SettingsGroup(TITLE, description = HELP) {
        if (model.isSetupSuggested) SetupRow(isFirst)
        model.assignments.forEachIndexed { index, assignment ->
            key(assignment.use) { AssignmentRow(assignment, isFirst = isFirst && index == 0 && !model.isSetupSuggested) }
        }
    }
    SettingsGroup("Your policies") {
        val (used, unused) = model.policies.partition { it.isUsed }
        used.forEach { key(it.id) { PolicyRow(it) } }
        if (used.isNotEmpty() && unused.isNotEmpty()) FieldLabel("Not used", Modifier.padding(horizontal = Space.m).padding(top = Space.m))
        unused.forEach { key(it.id) { PolicyRow(it) } }
        model.onAdd?.let { OpenRow("Add policy", it, icon = Icons.Rounded.Add, end = null) }
        if (!model.isSetupSuggested) SetupRow(isFirst = false)
    }
    SettingsMessage(model.ownFilesText, Modifier.padding(top = Space.xs))
}

@Composable
private fun AssignmentRow(
    model: PolicyAssignmentModel,
    isFirst: Boolean,
) {
    if (!model.canChange) {
        RowText(
            title = model.title,
            modifier = Modifier.scrollsWithKeys(isFirst).semantics(mergeDescendants = true) {},
            value = model.selected,
            detail = model.help,
        )
        return
    }
    var isOpen by rememberSaveable { mutableStateOf(false) }
    PressSurface(
        modifier = Modifier.keepsFocus(isFirst),
        pressModifier = Modifier.clickable(onClickLabel = "Change", role = Role.Button) { if (!model.isSaving) isOpen = true },
    ) {
        RowText(model.title, value = model.selected ?: "Not chosen", detail = model.help, problem = model.error) {
            if (model.isSaving) BusyMark() else Chevron()
        }
    }
    if (isOpen) OptionPicker(model.title, model.options, onClose = { isOpen = false }, help = model.help)
}

@Composable
private fun PolicyRow(model: PolicyRowModel) {
    @Composable
    fun Usage() {
        if (model.isUsed) Text(model.usage, style = MaterialTheme.typography.bodyMedium, color = detailColor)
    }
    val onOpen = model.onOpen
    if (onOpen == null) {
        RowText(model.name, Modifier.scrollsWithKeys().semantics(mergeDescendants = true) {}, detail = model.summary) { Usage() }
    } else {
        OpenRow(
            title = model.name,
            onClick = onOpen,
            detail = model.summary,
            end = {
                Usage()
                Chevron()
            },
        )
    }
}
