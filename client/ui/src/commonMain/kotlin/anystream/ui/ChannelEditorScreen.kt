/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.livetv.ClockText
import anystream.presentation.livetv.EditorButton
import anystream.presentation.livetv.EditorField
import anystream.presentation.livetv.EditorLine
import anystream.presentation.livetv.EditorTab
import anystream.presentation.livetv.Television
import anystream.presentation.livetv.TemplateCard
import anystream.presentation.livetv.editorLines
import anystream.presentation.livetv.openTab
import anystream.presentation.livetv.save
import anystream.ui.components.ChoiceChip
import anystream.ui.components.ScreenHeader
import anystream.ui.components.UpdatingBar
import anystream.ui.forms.ButtonKind
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.FormButton
import anystream.ui.forms.TextInput
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.WindowSize
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize

private val FALLBACK_COLOR = Color(0xFF683048)

/** All channels, or the one that is changed. */
@Composable
internal fun ChannelEditorScreen(
    tv: Television,
    clock: ClockText,
) {
    val draft = tv.draft
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(draft?.title ?: "Channels", tv::goBack) {
            if (draft != null) {
                FormButton("Save", tv::save, Modifier.keepsFocus().padding(end = Space.s), ButtonKind.MAIN, isBusy = tv.isBusy)
            }
        }
        if (draft != null) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = screenMargin),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                EditorTab.entries.forEach { tab ->
                    key(tab) {
                        ChoiceChip(tab.label, tab == draft.tab, { tv.openTab(tab) }, Modifier.keepsFocus(isFirst = tab == draft.tab))
                    }
                }
            }
        }
        UpdatingBar(tv.isBusy, "Loading")
        // Every page starts at its top.
        key(draft, draft?.tab) { EditorLines(tv.editorLines(clock), isFirst = draft == null) }
    }
}

@Composable
private fun ColumnScope.EditorLines(
    lines: List<EditorLine>,
    isFirst: Boolean,
) {
    val list = rememberLazyListState()
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(
            start = screenMargin,
            top = Space.s,
            end = screenMargin,
            bottom = Space.m + navigationBarHeight(),
        ),
        verticalArrangement = Arrangement.spacedBy(Space.m),
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .fadesAtEnds(list)
            .scrollsToEnds(list),
    ) {
        items(lines, key = EditorLine::key) { line -> Line(line, isFirst = isFirst && line === lines.first()) }
    }
}

@Composable
private fun Line(
    line: EditorLine,
    isFirst: Boolean,
) = Column(
    modifier = if (line.cards.isEmpty()) Modifier.widthIn(max = 720.dp).fillMaxWidth() else Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(Space.xs),
) {
    val type = MaterialTheme.typography
    if (line.text.isNotEmpty()) {
        Text(
            text = line.text,
            modifier = if (line.isHeading) Modifier.padding(top = Space.s).semantics { heading() } else Modifier,
            style = if (line.isHeading) type.titleLarge else type.bodyLarge,
        )
    }
    line.detail?.let { Text(it, style = type.bodyMedium, color = colors.onSurfaceVariant) }
    line.field?.let { Field(it) }
    if (line.cards.isNotEmpty()) TemplateCards(line.cards)
    if (line.buttons.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.keepsFocusInside(),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalArrangement = Arrangement.spacedBy(Space.xxs),
        ) {
            line.buttons.forEachIndexed { index, button -> key(index) { LineButton(button, isFirst && index == 0) } }
        }
    }
}

@Composable
private fun LineButton(
    button: EditorButton,
    isFirst: Boolean,
) {
    val modifier = Modifier.keepsFocus(isFirst)
    val isOn = button.isOn
    if (isOn == null) {
        FormButton(
            text = button.label,
            onClick = button.onClick,
            modifier = modifier,
            kind = if (button.isMain) ButtonKind.MAIN else ButtonKind.NORMAL,
            label = button.spoken,
        )
    } else {
        ChoiceChip(button.label, isOn, button.onClick, modifier, description = button.spoken.takeIf { it != button.label })
    }
}

@Composable
private fun Field(field: EditorField) {
    val softKeyboard = LocalSoftwareKeyboardController.current

    fun finish() {
        softKeyboard?.hide()
        field.onDone()
    }
    Column {
        FieldLabel(field.label)
        TextInput(
            value = field.value,
            onValueChange = field.onChange,
            name = field.label,
            end = FieldEnd(hasNext = false, onDone = ::finish),
            keyboard = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.keepsFocus(),
        )
    }
}

@Composable
private fun TemplateCards(cards: List<TemplateCard>) {
    val isCompact = windowSize == WindowSize.COMPACT
    FlowRow(
        modifier = Modifier.keepsFocusInside(),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        cards.forEach { card ->
            key(card.id) {
                Surface(
                    onClick = card.onClick,
                    modifier = (if (isCompact) Modifier.fillMaxWidth() else Modifier.width(220.dp))
                        .keepsFocus()
                        .focusShape(Corners.medium),
                    shape = Corners.medium,
                    color = card.color.toColor(),
                    contentColor = Color.White,
                ) {
                    Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        ChannelMark(card.logo, card.initials, isSmall = false)
                        Text(card.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(card.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/** From "#80305c". */
private fun String.toColor(): Color = removePrefix("#").toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: FALLBACK_COLOR
