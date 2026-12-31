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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import anystream.models.api.PolicyMissing
import anystream.presentation.policies.PolicyChoiceModel
import anystream.presentation.policies.PolicyItemModel
import anystream.presentation.policies.PolicyOptionModel
import anystream.presentation.policies.PolicyTextInput
import anystream.presentation.policies.label
import anystream.presentation.settings.pages.FieldKind
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldError
import anystream.ui.forms.FieldHelp
import anystream.ui.forms.FormButton
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormIconButton
import anystream.ui.forms.FormPart
import anystream.ui.forms.FormPartEffect
import anystream.ui.forms.FormRowPlace
import anystream.ui.forms.LocalFormFrame
import anystream.ui.forms.LocalFormRow
import anystream.ui.forms.OptionColor
import anystream.ui.forms.OptionCorners
import anystream.ui.forms.OptionRow
import anystream.ui.forms.PartButton
import anystream.ui.forms.PressSurface
import anystream.ui.forms.RowContent
import anystream.ui.forms.TextInput
import anystream.ui.forms.keyboard
import anystream.ui.forms.takesFormFocus
import anystream.ui.theme.Space
import anystream.ui.theme.colors

/** There are some hundred languages, but only a few codecs. */
private const val SEARCHED_LIST = 12

/** All languages at once would be slow, above all on a TV. */
private const val MOST_ROWS = 50

private const val IMPORTANCE = "importance"
private const val CHOICES = "choices"
private const val ADDING = "add"
private const val REST = "rest"

/** One item of a policy: how much it counts, what is best and what happens without that. It changes at once, saving is on the page. */
@Composable
internal fun PolicyItemFrame(
    item: PolicyItemModel,
    onClose: () -> Unit,
) = FormFrame(
    title = item.name,
    mainText = "Done",
    onMain = onClose,
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
    hasCancel = false,
) {
    val frame = LocalFormFrame.current
    if (frame?.openRow == ADDING && item.addable.isNotEmpty()) {
        FormPartEffect(FormPart(ADDING, addLabel(item), PartButton.NONE), onBack = frame::close)
        AddableList(item.addable, onChoose = frame::close)
        return@FormFrame
    }
    FrameHelp(item.help)
    Part(IMPORTANCE, 0) { ImportanceBar(item.importance, item.onImportance) }
    Part(CHOICES, 1) {
        Column(Modifier.padding(top = Space.m)) {
            item.choices.forEach { choice ->
                key(choice.value) {
                    ChoiceRow(choice, hasOrder = item.choices.any { it.onMoveUp != null || it.onMoveDown != null }) {
                        choice.onRemove?.invoke()
                        // It had the focus, or its menu.
                        frame?.focus?.request(CHOICES)
                    }
                }
            }
        }
    }
    Part(ADDING, 2) {
        item.textInput?.let { TextEntry(it) }
        if (item.addable.isNotEmpty()) {
            FormButton(
                text = addLabel(item),
                onClick = { frame?.open(ADDING) },
                modifier = Modifier.fillMaxWidth().padding(top = Space.xs).takesFormFocus(),
                icon = Icons.Rounded.Add,
            )
        }
    }
    item.error?.let { FieldError(it) }
    Part(REST, 3) {
        item.missing?.let { MissingOptions(it, item.onMissing) }
        PointsRow(item)
        FormButton(
            text = "Remove this item",
            onClick = {
                onClose()
                item.onRemove()
            },
            modifier = Modifier.fillMaxWidth().padding(top = Space.m).takesFormFocus(),
        )
    }
}

private fun addLabel(item: PolicyItemModel): String = if (item.type in LANGUAGES) "Add a language" else "Add a choice"

private val LANGUAGES = setOf("language", "subtitles")

/** In the order in which a remote control starts and returns. */
@Composable
private fun Part(
    id: String,
    index: Int,
    content: @Composable () -> Unit,
) = CompositionLocalProvider(LocalFormRow provides FormRowPlace(id, index), content = content)

@Composable
private fun PartTitle(text: String) =
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = Space.l, bottom = Space.xs).semantics { heading() },
    )

/** @param hasOrder all rows have the buttons then, so that they stay below each other and keep the focus. */
@Composable
private fun ChoiceRow(
    choice: PolicyChoiceModel,
    hasOrder: Boolean,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp)) {
            if (choice.isNever) {
                Icon(Icons.Rounded.Block, contentDescription = null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            } else {
                choice.place?.let { Text("$it", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
            }
        }
        Column(Modifier.weight(1f).padding(vertical = Space.xxs)) {
            Text(
                text = choice.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (choice.isNever) colors.onSurfaceVariant else colors.onSurface,
            )
            if (choice.isNever) Text("Never", style = MaterialTheme.typography.bodyMedium, color = colors.error)
        }
        if (hasOrder && !choice.isNever) {
            MoveButton(Icons.Rounded.ArrowUpward, "Move ${choice.name} up", choice.onMoveUp)
            MoveButton(Icons.Rounded.ArrowDownward, "Move ${choice.name} down", choice.onMoveDown)
        }
        val never = choice.onNever?.let { onNever ->
            if (choice.isNever) {
                MenuAction("Allow again", Icons.Rounded.Add, onClick = onNever)
            } else {
                MenuAction("Never take", Icons.Rounded.Block, detail = "Releases with it are refused.", onClick = onNever)
            }
        }
        val remove = choice.onRemove?.let { MenuAction("Remove", Icons.Rounded.Close, onClick = onRemove) }
        OverflowMenu(
            groups = listOf(MenuGroup(never, remove)),
            label = "More for ${choice.name}",
            modifier = Modifier.takesFormFocus(),
            title = choice.name,
            isFilled = false,
        )
    }
}

/** At the end of the list it does nothing, but keeps the focus. */
@Composable
private fun MoveButton(
    icon: ImageVector,
    label: String,
    onMove: (() -> Unit)?,
) = FormIconButton(icon, label, onClick = { onMove?.invoke() }, Modifier.takesFormFocus(), isEnabled = onMove != null)

@Composable
private fun MissingOptions(
    selected: PolicyMissing,
    onChoose: (PolicyMissing) -> Unit,
) {
    PartTitle("If the first choice isn't there")
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        PolicyMissing.entries.forEach { missing ->
            key(missing) { OptionRow(missing.label, isChosen = missing == selected, onChoose = { onChoose(missing) }) }
        }
    }
}

/** For everything between the names of the importance. */
@Composable
private fun PointsRow(item: PolicyItemModel) {
    PartTitle("Points")
    Row(verticalAlignment = Alignment.CenterVertically) {
        val points = item.points
        FormIconButton(
            icon = Icons.Rounded.Remove,
            label = "Fewer points",
            onClick = { item.onPoints(points - 1) },
            modifier = Modifier.takesFormFocus(),
            isEnabled = points > 0,
        )
        Text("$points", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = Space.m))
        FormIconButton(
            icon = Icons.Rounded.Add,
            label = "More points",
            onClick = { item.onPoints(points + 1) },
            modifier = Modifier.takesFormFocus(),
            isEnabled = points < item.maxPoints,
        )
    }
}

/** Something that only the user knows, like the name of a group. */
@Composable
internal fun TextEntry(
    input: PolicyTextInput,
    modifier: Modifier = Modifier,
    button: String = "Add",
) {
    var text by rememberSaveable { mutableStateOf("") }

    fun add() {
        if (text.isNotBlank()) input.onAdd(text)
        text = ""
    }
    Row(
        modifier = modifier.fillMaxWidth().padding(top = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextInput(
            value = text,
            onValueChange = { text = it },
            name = input.label,
            end = FieldEnd(hasNext = false, onDone = ::add),
            keyboard = FieldKind.PATH.keyboard(ImeAction.Done),
            modifier = Modifier.weight(1f),
            example = input.label,
        )
        FormButton(button, ::add, Modifier.takesFormFocus(), isEnabled = text.isNotBlank())
    }
}

/** Everything that can be added, with its explanation. A search is at the top of long lists. */
@Composable
private fun AddableList(
    options: List<PolicyOptionModel>,
    onChoose: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val isSearchable = options.size > SEARCHED_LIST
    val found = if (isSearchable) options.filter { it.name.contains(query.trim(), ignoreCase = true) } else options
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (isSearchable) {
            // A remote control starts in the list and finds it above.
            Part("search", 1) {
                TextInput(
                    value = query,
                    onValueChange = { query = it },
                    name = "Search",
                    end = FieldEnd(hasNext = false, onDone = {}),
                    keyboard = FieldKind.PATH.keyboard(ImeAction.Search),
                    example = "Search",
                )
            }
        }
        if (found.isEmpty()) FieldHelp("Nothing found")
        Part("options", 0) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                found.take(MOST_ROWS).forEach { key(it.id) { AddableRow(it, onChoose) } }
            }
        }
        if (found.size > MOST_ROWS) FieldHelp("Search to find more.")
    }
}

@Composable
private fun AddableRow(
    option: PolicyOptionModel,
    onChoose: () -> Unit,
) = PressSurface(
    modifier = Modifier.takesFormFocus(),
    pressModifier = Modifier.clickable(role = Role.Button) {
        option.onSelect()
        onChoose()
    },
    shape = OptionCorners,
    color = OptionColor,
) { RowContent(option.name, detail = option.help) }

@Composable
internal fun AddItemFrame(
    options: List<PolicyOptionModel>,
    onClose: () -> Unit,
) = FormFrame(
    title = "Add another item",
    mainText = null,
    onMain = {},
    onClose = onClose,
    hasChanges = false,
    isBusy = false,
) { AddableList(options, onChoose = onClose) }
