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
package anystream.ui.sites

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.things.AddSiteModel
import anystream.presentation.settings.things.SiteSearchModel
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FramePlace
import anystream.ui.forms.ListFrame
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.StepsScreen
import anystream.ui.forms.TextInput
import anystream.ui.forms.fieldSpace
import anystream.ui.forms.isWindowLow
import anystream.ui.forms.keyboard
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically
import anystream.ui.util.windowSize

/** Finds a site among all that can be added, and asks for what it needs. The search stays behind the form, so Back leads to the same list. */
@Composable
internal fun AddSiteScreen(
    model: AddSiteModel,
    modifier: Modifier = Modifier,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val isLow = isWindowLow()
    val place = if (isTelevision || isLow || windowSize == WindowSize.COMPACT) FramePlace.SCREEN else FramePlace.DIALOG
    val form = model.form
    ListFrame(
        place = place,
        title = model.title,
        onClose = model.onClose,
        modifier = when {
            place != FramePlace.DIALOG -> modifier

            // It takes this place.
            form != null -> modifier.dialogSize().alpha(0f)

            else -> modifier.dialogSize()
        },
    ) {
        // Below each other they would leave no room for the sites.
        if (isTelevision || (isLow && windowSize != WindowSize.COMPACT)) {
            Row(Modifier.weight(1f)) {
                Column(
                    modifier = Modifier
                        .width(if (isTelevision) 320.dp else 280.dp)
                        .fillMaxHeight()
                        .scrollsVertically()
                        .padding(start = fieldSpace, end = Space.m, bottom = fieldSpace),
                    verticalArrangement = Arrangement.spacedBy(Space.xs),
                ) {
                    SearchInput(model.search)
                    if (model.search.sites != null) FilterRows(model.search)
                }
                SiteList(model.search, Modifier.weight(1f))
            }
        } else {
            Filters(model.search, isBroken = place == FramePlace.DIALOG)
            SiteList(model.search, Modifier.weight(1f))
        }
    }
    if (form == null) return
    var isAsking by rememberSaveable { mutableStateOf(false) }
    val onBack = form.onBack
    StepsScreen(form.copy(onBack = onBack?.let { back -> { if (form.isUnsaved) isAsking = true else back() } }))
    if (isAsking && onBack != null) {
        // Another site starts with an empty form.
        QuestionDialog(
            title = "Discard what you entered?",
            text = null,
            confirm = "Discard",
            onDismiss = { isAsking = false },
            onConfirm = {
                isAsking = false
                onBack()
            },
            stay = "Keep editing",
        )
    }
}

/** As high for a single site as for many, or it would jump while somebody types. */
private fun Modifier.dialogSize(): Modifier =
    widthIn(max = 700.dp)
        .fillMaxWidth()
        .heightIn(max = 680.dp)
        .fillMaxHeight()

@Composable
private fun ColumnScope.Filters(
    search: SiteSearchModel,
    isBroken: Boolean,
) {
    SearchInput(search, Modifier.padding(horizontal = fieldSpace))
    if (search.sites == null) {
        // Nothing moves when they are there.
        Spacer(Modifier.height(56.dp))
    } else if (isBroken) {
        FlowRow(
            modifier = Modifier.padding(horizontal = fieldSpace, vertical = Space.xxs),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
        ) { FilterChips(search) }
    } else {
        FilterLine(search)
    }
}

/** On phones the keyboard is there at once, as there are too many sites to look through. */
@Composable
private fun SearchInput(
    search: SiteSearchModel,
    modifier: Modifier = Modifier,
) {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    val field = remember { FocusRequester() }
    var wasOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!wasOpened) field.requestFocus()
        wasOpened = true
    }
    TextInput(
        value = search.text,
        onValueChange = search.onTextChange,
        name = search.hint,
        end = FieldEnd(hasNext = false, onDone = {
            // A remote control continues with the sites.
            val direction = if (keyFocus.isTelevision) FocusDirection.Right else FocusDirection.Down
            if (!keyFocus.isShown || !focusManager.moveFocus(direction)) focusManager.clearFocus()
        }),
        keyboard = FieldKind.PATH.keyboard(ImeAction.Search),
        modifier = modifier.keepsFocus(isFirst = true).focusRequester(field),
        example = search.hint,
    )
}
