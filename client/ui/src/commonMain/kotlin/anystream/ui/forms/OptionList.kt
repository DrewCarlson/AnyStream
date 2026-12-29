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
package anystream.ui.forms

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import anystream.models.UserPublic
import anystream.models.api.SettingOption
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingControl
import anystream.ui.components.Avatar
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus

private val COLOR_MARGIN = 5.dp

/** More options than fit on most phones. */
private const val LONG_LIST = 10

/** All languages for example, but not all times of a day. */
private const val SEARCHED_LIST = 50

/** One of several answers. */
@Composable
internal fun OptionRow(
    title: String,
    isChosen: Boolean,
    onChoose: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    isEnabled: Boolean = true,
    person: UserPublic? = null,
) = PressSurface(
    pressModifier = Modifier
        .selectable(selected = isChosen, role = Role.RadioButton) { if (isEnabled) onChoose() }
        .semantics { if (!isEnabled) disabled() },
    modifier = modifier.takesFormFocus(isChosen),
    shape = OptionCorners,
    color = OptionColor,
) {
    RowContent(
        title = title,
        modifier = Modifier.alpha(if (isEnabled) 1f else 0.5f),
        detail = detail,
        start = person?.let { { Avatar(it, 32.dp) } },
    ) { RadioMark(isChosen) }
}

/** An answer beside others. */
@Composable
internal fun CheckRow(
    title: String,
    isChosen: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) = PressSurface(
    pressModifier = Modifier.toggleable(value = isChosen, role = Role.Checkbox, onValueChange = onChange),
    modifier = modifier.takesFormFocus(),
    shape = OptionCorners,
    color = OptionColor,
) {
    RowContent(title) { CheckMark(isChosen) }
}

@Composable
internal fun SwitchRow(
    title: String,
    isOn: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
) = PressSurface(
    pressModifier = Modifier
        .toggleable(value = isOn, role = Role.Switch) { if (isEnabled) onChange(it) }
        .semantics { if (!isEnabled) disabled() },
    modifier = modifier.takesFormFocus(),
    shape = OptionCorners,
    color = OptionColor,
) {
    RowContent(title) { SwitchMark(isOn) }
}

/** Shows an answer and opens all others. */
@Composable
internal fun PickRow(
    title: String,
    value: String?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) = PressSurface(
    pressModifier = Modifier.clickable(onClickLabel = "Change", role = Role.Button, onClick = onOpen),
    modifier = modifier.takesFormFocus(),
    shape = OptionCorners,
    color = OptionColor,
) {
    RowContent(title, detail = value) {
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = detailColor, modifier = Modifier.size(22.dp))
    }
}

/**
 * @param examples by option, below its name.
 * @param people by option, for those who stand for somebody.
 */
@Composable
internal fun OptionList(
    options: List<SettingOption>,
    selected: String?,
    onChoose: (String) -> Unit,
    modifier: Modifier = Modifier,
    examples: Map<String, String> = emptyMap(),
    people: Map<String, UserPublic> = emptyMap(),
) = Column(modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    val first = remember { selected }
    var query by rememberSaveable { mutableStateOf("") }
    val isSearchable = options.size > SEARCHED_LIST && !LocalKeyFocus.current.isTelevision
    if (isSearchable) SearchInput(query, { query = it })
    // The search stays in view, so the present answer comes to it.
    val shown = if (isSearchable) options.matching(query).sortedByDescending { it.value == first } else options
    if (shown.isEmpty()) FieldHelp("Nothing found")
    shown.forEach { option ->
        key(option.value) {
            OptionRow(
                title = option.title,
                isChosen = option.value == selected,
                onChoose = { onChoose(option.value) },
                modifier = if (!isSearchable && options.size > LONG_LIST && option.value == first) Modifier.startsInView() else Modifier,
                detail = examples[option.value],
                person = people[option.value],
            )
        }
    }
}

/** Keys move to the chosen option anyway, but touch doesn't. */
@Composable
internal fun Modifier.startsInView(): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(requester) {
        // Before it is placed nothing would happen.
        withFrameNanos {}
        requester.bringIntoView()
    }
    return bringIntoViewRequester(requester)
}

/** Long lists have a search, except on TVs, where moving through them is quicker than typing. */
@Composable
internal fun CheckList(
    control: SettingControl.Choices,
    onChange: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val isSearchable = control.isSearchable && !LocalKeyFocus.current.isTelevision
    val shown = if (isSearchable) control.options.matching(query) else control.options
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (isSearchable) {
            SearchInput(query, { query = it })
        }
        shown.forEach { option ->
            key(option.value) {
                CheckRow(
                    title = option.title,
                    isChosen = option.value in control.selected,
                    onChange = { isChosen ->
                        val chosen = if (isChosen) control.selected + option.value else control.selected - option.value
                        // In the order of the list, so that going back to what is saved is no change.
                        val order = control.options.map { it.value }
                        onChange(order.filter { it in chosen } + chosen.filter { it !in order })
                    },
                )
            }
        }
        if (shown.isEmpty()) FieldHelp(if (control.options.isEmpty()) "There is nothing to choose from." else "Nothing found")
    }
}

@Composable
private fun SearchInput(
    query: String,
    onSearch: (String) -> Unit,
) = TextInput(
    value = query,
    onValueChange = onSearch,
    name = "Search",
    end = FieldEnd(hasNext = false, onDone = {}),
    keyboard = FieldKind.PATH.keyboard(ImeAction.Search),
    example = "Search",
)

private fun List<SettingOption>.matching(query: String) = filter { it.title.contains(query.trim(), ignoreCase = true) }

/** Of something like #3b82f6. */
private fun String.toColor(): Color {
    val rgb = removePrefix("#").toLongOrNull(16)?.takeIf { length == 7 } ?: return Color.Gray
    return Color(0xFF000000 or rgb)
}

@Composable
internal fun ColorList(
    control: SettingControl.Color,
    onChoose: (String) -> Unit,
    modifier: Modifier = Modifier,
) = Column(modifier) {
    FlowRow(
        // The space around the colors is for the focus.
        modifier = Modifier.offset(x = -COLOR_MARGIN).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        control.options.forEach { option ->
            key(option.value) {
                val isChosen = option.value == control.selected
                PressSurface(
                    pressModifier = Modifier
                        .selectable(selected = isChosen, role = Role.RadioButton) { onChoose(option.value) }
                        .semantics { contentDescription = option.title },
                    modifier = Modifier.takesFormFocus(isChosen),
                    shape = CircleShape,
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .padding(COLOR_MARGIN)
                            .clip(CircleShape)
                            .background(option.value.toColor()),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isChosen) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }
        }
    }
    control.options.find { it.value == control.selected }?.let { FieldHelp(it.title) }
}

/** Two or more short answers beside each other, like units. */
@Composable
internal fun Segments(
    options: List<SettingOption>,
    selected: String?,
    onChoose: (String) -> Unit,
    modifier: Modifier = Modifier,
) = FlowRow(
    modifier = modifier.selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(Space.xs),
    verticalArrangement = Arrangement.spacedBy(Space.xs),
) {
    options.forEach { option ->
        key(option.value) {
            val isChosen = option.value == selected
            PressSurface(
                pressModifier = Modifier.selectable(selected = isChosen, role = Role.RadioButton) { onChoose(option.value) },
                // The focus starts in the field for the number.
                modifier = Modifier.takesFormFocus(),
                shape = FieldCorners,
                color = if (isChosen) Color.White.copy(alpha = 0.2f) else OptionColor,
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(width = 84.dp, height = optionHeight), contentAlignment = Alignment.Center) {
                    Text(option.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                }
                if (isChosen && LocalIsInverted.current) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.align(Alignment.CenterStart).size(16.dp))
                }
            }
        }
    }
}
