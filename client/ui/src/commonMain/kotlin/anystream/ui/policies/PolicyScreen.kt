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
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import anystream.presentation.policies.PolicyEditorModel
import anystream.presentation.policies.PolicyImportance
import anystream.presentation.policies.PolicyItemModel
import anystream.presentation.policies.PolicyOfferModel
import anystream.presentation.policies.PolicyTimeModel
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingAmount
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.ScreenHeader
import anystream.ui.forms.ActionItem
import anystream.ui.forms.AmountInput
import anystream.ui.forms.ButtonKind
import anystream.ui.forms.ButtonRow
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldError
import anystream.ui.forms.FormButton
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormProblem
import anystream.ui.forms.PressSurface
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.TextInput
import anystream.ui.forms.detailColor
import anystream.ui.forms.keyboard
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.pages.Chevron
import anystream.ui.settings.pages.OpenRow
import anystream.ui.settings.pages.RowText
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.bottomInset
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsVertically
import anystream.ui.util.windowSize
import anystream.ui.video.moveFocus

/** From this width on, what the policy would pick is beside it. */
private val SIDE_BY_SIDE = 860.dp
private val PREVIEW_WIDTH = 360.dp

private const val PREVIEW_LABEL = "See what it would pick"

// What is open above the page.
private const val OPEN_NAME = "name"
private const val OPEN_START = "start"
private const val OPEN_ADD = "add"
private const val OPEN_PREVIEW = "preview"
private const val OPEN_ITEM = "item "
private const val OPEN_TIME = "time "

/** Changes one policy. Each item is a row that opens its choices. */
@Composable
internal fun PolicyScreen(
    model: PolicyEditorModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (model) {
        PolicyEditorModel.Loading, PolicyEditorModel.Unsupported -> {
            Column(modifier.fillMaxSize()) {
                ScreenHeader("", onBackClick, Modifier.listWidth(), margin = Space.m)
                LoadingRows(count = 7)
            }
        }

        is PolicyEditorModel.Failed -> {
            Column(modifier.fillMaxSize()) {
                ScreenHeader("", onBackClick, Modifier.listWidth(), margin = Space.m)
                if (model.isForbidden) {
                    EmptyState("You can't change policies. Ask a server administrator for permission.", Icons.Rounded.Lock)
                } else {
                    ErrorState("Couldn't load this policy. Check your connection.", model.onRetry)
                }
            }
        }

        is PolicyEditorModel.Ready -> {
            PolicyPage(model, onBackClick, modifier)
        }
    }
}

@Composable
private fun PolicyPage(
    model: PolicyEditorModel.Ready,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var isLeaving by rememberSaveable { mutableStateOf(false) }
    val isTelevision = LocalKeyFocus.current.isTelevision
    val leave = { if (model.hasChanges) isLeaving = true else onBackClick() }
    BackHandler(enabled = model.hasChanges || model.isSaving) { if (!model.isSaving) isLeaving = true }
    OpenAddedItem(model.addedId) { open = OPEN_ITEM + it }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val hasPreviewBeside = maxWidth >= SIDE_BY_SIDE && !isTelevision
        val save = remember { FocusRequester() }
        Row {
            Column(Modifier.weight(1f)) {
                ScreenHeader(
                    title = model.title,
                    onBackClick = leave,
                    modifier = Modifier.listWidth(),
                    subtitle = model.preview.shortText.takeUnless { hasPreviewBeside },
                    margin = Space.m,
                )
                PageRows(model, onOpen = { open = it }, Modifier.weight(1f).leadsRightTo(save))
                PageButtons(
                    model = model,
                    onPreview = { open = OPEN_PREVIEW }.takeUnless { hasPreviewBeside },
                    save = save,
                )
            }
            if (hasPreviewBeside) {
                Column(
                    Modifier
                        .width(PREVIEW_WIDTH)
                        .scrollsVertically()
                        .padding(top = Space.m, end = Space.m)
                        .bottomInset(),
                ) { PolicyPreviewCard(model.preview) }
            }
        }
    }

    OpenPart(model, open, onClose = { open = null })
    if (isLeaving && model.hasChanges) {
        QuestionDialog(
            title = "Discard your changes?",
            text = null,
            stay = "Keep editing",
            confirm = "Discard",
            onDismiss = { isLeaving = false },
            onConfirm = {
                isLeaving = false
                model.onDiscard()
                onBackClick()
            },
        )
    }
    model.question?.let { QuestionDialog(it) }
    model.offer?.let { OfferDialog(it) }
}

/** Nobody adds something without wanting to choose what it is about. */
@Composable
private fun OpenAddedItem(
    addedId: Int?,
    onOpen: (Int) -> Unit,
) {
    val currentOnOpen by rememberUpdatedState(onOpen)
    var seen by remember { mutableStateOf(addedId) }
    LaunchedEffect(addedId) {
        if (addedId != null && addedId != seen) currentOnOpen(addedId)
        seen = addedId
    }
}

/** With a remote control, saving is one press away from every row. */
@Composable
private fun Modifier.leadsRightTo(target: FocusRequester): Modifier {
    val focusManager = LocalFocusManager.current
    if (!LocalKeyFocus.current.isTelevision) return this
    return onKeyEvent { event ->
        event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight && (focusManager.moveFocus(event) || target.requestFocus())
    }
}

@Composable
private fun PageRows(
    model: PolicyEditorModel.Ready,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    Column(
        modifier
            .fillMaxWidth()
            .fadesAtEnds(scroll)
            .scrollsVertically(scroll)
            .listWidth()
            .padding(bottom = Space.m),
    ) {
        SettingsMessage(model.text)
        model.notice?.let { SettingsMessage(it) }
        SettingsGroup(title = null) {
            PressSurface(
                modifier = Modifier.keepsFocus(isFirst = model.isNew),
                pressModifier = Modifier.clickable(role = Role.Button) { onOpen(OPEN_NAME) },
            ) { RowText("Name", value = model.name.ifBlank { "Not set" }, problem = model.nameError) { Chevron() } }
            if (model.starts.isNotEmpty()) {
                OpenRow("Start with", { onOpen(OPEN_START) }, value = model.starts.find { it.isSelected }?.name)
            }
        }
        SettingsGroup(
            title = "What matters to you",
            modifier = Modifier.keepsFocusInside().focusGroup(),
            description = "The more important an item, the more it counts. Several smaller ones can outweigh a bigger one.",
        ) {
            model.items.forEachIndexed { index, item ->
                key(item.id) { ItemRow(item, { onOpen(OPEN_ITEM + item.id) }, isFirst = index == 0 && !model.isNew) }
            }
            if (model.addable.isNotEmpty()) {
                OpenRow("Add another item", { onOpen(OPEN_ADD) }, icon = Icons.Rounded.Add, end = null)
            }
        }
        model.keptText?.let { SettingsMessage(it) }
        SettingsGroup("Waiting and replacing") {
            model.times.forEach { time -> key(time.id) { TimeRow(time) { onOpen(OPEN_TIME + time.id) } } }
        }
        SettingsMessage("Saving doesn't replace files you already have. You can choose that afterwards.")
        model.delete?.let { SettingsGroup(title = null) { ActionItem(it) } }
    }
}

@Composable
private fun ItemRow(
    item: PolicyItemModel,
    onOpen: () -> Unit,
    isFirst: Boolean,
) = PressSurface(
    modifier = Modifier.keepsFocus(isFirst),
    pressModifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
) {
    val isOff = item.importance == PolicyImportance.OFF
    RowText(item.name, detail = item.summary, problem = item.error) {
        Text(
            text = item.importanceText,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isOff) FontWeight.Normal else FontWeight.SemiBold,
            color = if (isOff) detailColor else LocalContentColor.current,
        )
        Chevron()
    }
}

@Composable
private fun TimeRow(
    time: PolicyTimeModel,
    onOpen: () -> Unit,
) = PressSurface(
    modifier = Modifier.keepsFocus(),
    pressModifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
) {
    val value = "${time.amount} ${if (time.amount.trim() == "1") time.unit.singular else time.unit.plural}"
    // Paler as long as no item needs it.
    RowText(time.title, value = value, detail = time.help, problem = time.error, isEnabled = time.isUsed) { Chevron() }
}

/** Always in sight, however long the policy is. */
@Composable
private fun PageButtons(
    model: PolicyEditorModel.Ready,
    onPreview: (() -> Unit)?,
    save: FocusRequester,
) {
    Column(
        modifier = Modifier
            .drawBehind { drawLine(colors.outlineVariant, Offset.Zero, Offset(size.width, 0f), strokeWidth = 1.dp.toPx()) }
            .listWidth()
            .padding(horizontal = Space.m, vertical = 10.dp)
            .bottomInset(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.End,
    ) {
        // A dialog shows it otherwise.
        model.error?.takeIf { model.question == null && model.offer == null }?.let { FormProblem(it) }

        @Composable
        fun Buttons(modifier: Modifier = Modifier) {
            onPreview?.let { FormButton(PREVIEW_LABEL, it, modifier.keepsFocus()) }
            FormButton(
                text = "Save",
                onClick = model.onSave,
                modifier = modifier.focusRequester(save).keepsFocus(),
                kind = ButtonKind.MAIN,
                isBusy = model.isSaving,
                isEnabled = model.canSave || model.isSaving,
            )
        }
        if (windowSize == WindowSize.COMPACT) Buttons(Modifier.fillMaxWidth()) else ButtonRow(isEqual = false) { Buttons() }
    }
}

@Composable
private fun OpenPart(
    model: PolicyEditorModel.Ready,
    open: String?,
    onClose: () -> Unit,
) {
    when {
        open == null -> Unit

        open == OPEN_NAME -> NameFrame(model, onClose)

        open == OPEN_START -> OptionPicker("Start with", model.starts, onClose)

        // The added one opens next.
        open == OPEN_ADD -> AddItemFrame(model.addable, onClose)

        open == OPEN_PREVIEW -> PolicyPreviewFrame(model.preview, onClose)

        open.startsWith(OPEN_ITEM) -> model.items.find { OPEN_ITEM + it.id == open }?.let { PolicyItemFrame(it, onClose) }

        else -> model.times.find { OPEN_TIME + it.id == open }?.let { TimeFrame(it, onClose) }
    }
}

@Composable
private fun NameFrame(
    model: PolicyEditorModel.Ready,
    onClose: () -> Unit,
) = FormFrame(
    title = "Name",
    mainText = "Done",
    onMain = onClose,
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
    isLow = true,
    hasCancel = false,
) {
    TextInput(
        value = model.name,
        onValueChange = model.onName,
        name = "Name",
        end = FieldEnd(hasNext = false, onDone = onClose),
        keyboard = FieldKind.TEXT.keyboard(ImeAction.Done),
        error = model.nameError,
        example = "Movies in 4K",
    )
    model.nameError?.let { FieldError(it) }
}

@Composable
private fun TimeFrame(
    time: PolicyTimeModel,
    onClose: () -> Unit,
) = FormFrame(
    title = time.title,
    mainText = "Done",
    onMain = onClose,
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
    isLow = true,
    hasCancel = false,
) {
    FrameHelp(time.help)
    val hasUnits = time.units.size > 1
    AmountInput(
        amount = SettingAmount(time.amount, time.unit),
        onChange = { entered ->
            if (entered.text != time.amount) time.onAmount(entered.text)
            entered.unit?.takeIf { it != time.unit }?.let(time.onUnit)
        },
        units = if (hasUnits) time.units else emptyList(),
        unit = time.unit.plural.takeUnless { hasUnits },
        name = time.title,
        end = FieldEnd(hasNext = false, onDone = onClose),
        error = time.error,
    )
    time.error?.let { FieldError(it) }
    if (!time.isUsed) SettingsNote("No item waits or is replaced later, so this isn't used now.")
}

@Composable
private fun SettingsNote(text: String) =
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(top = Space.m),
    )

/** The focus starts at what leaves the files alone, and so does closing it. */
@Composable
private fun OfferDialog(offer: PolicyOfferModel) =
    QuestionDialog(
        title = offer.title,
        text = (listOf(offer.text) + offer.titles.joinToString("\n")).filter { it.isNotEmpty() }.joinToString("\n\n"),
        confirm = offer.confirm,
        onDismiss = offer.onKeep,
        onConfirm = offer.onReplace,
        stay = "Keep my files",
        isDangerous = false,
        isBusy = offer.isBusy,
        error = offer.error,
    )
