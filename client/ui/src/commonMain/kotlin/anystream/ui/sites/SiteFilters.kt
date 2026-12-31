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

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import anystream.presentation.settings.things.SiteFilterModel
import anystream.presentation.settings.things.SiteSearchModel
import anystream.ui.components.ActionMenu
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.forms.PickRow
import anystream.ui.forms.SwitchRow
import anystream.ui.forms.fieldSpace
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus

private val SiteFilterModel.selectedTitle: String get() = options.find { it.value == selected }?.title ?: title

/** One line of chips, which a finger can move. */
@Composable
internal fun FilterLine(search: SiteSearchModel) =
    Row(
        modifier = Modifier
            .focusGroup()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = fieldSpace, vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) { FilterChips(search) }

@Composable
internal fun FilterChips(search: SiteSearchModel) {
    search.filters.forEach { filter ->
        key(filter.id) {
            WithOptions(filter) { onOpen ->
                ChoiceChip(
                    label = filter.selectedTitle,
                    isSelected = filter.isChanged,
                    onClick = onOpen,
                    modifier = Modifier.keepsFocus(),
                    trailingIcon = Icons.Rounded.KeyboardArrowDown,
                    description = "${filter.title}: ${filter.selectedTitle}",
                )
            }
        }
    }
    val withoutAccount = search.withoutAccount
    ChoiceChip(
        label = withoutAccount.title,
        isSelected = withoutAccount.isOn,
        onClick = { withoutAccount.onChange(!withoutAccount.isOn) },
        modifier = Modifier.keepsFocus(),
        icon = Icons.Rounded.Check.takeIf { withoutAccount.isOn },
    )
}

/** Below each other, for the side of a TV. */
@Composable
internal fun FilterRows(search: SiteSearchModel) {
    search.filters.forEach { filter ->
        key(filter.id) {
            WithOptions(filter) { onOpen -> PickRow(filter.title, filter.selectedTitle, onOpen, Modifier.keepsFocus()) }
        }
    }
    val withoutAccount = search.withoutAccount
    SwitchRow(withoutAccount.title, withoutAccount.isOn, withoutAccount.onChange, Modifier.keepsFocus())
}

/** A sheet on phones, else a menu below what was pressed. */
@Composable
private fun WithOptions(
    filter: SiteFilterModel,
    content: @Composable (onOpen: () -> Unit) -> Unit,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Box {
        content { isOpen = true }
        if (!isOpen) return@Box
        val options = filter.options.map { option ->
            MenuAction(option.title, isSelected = option.value == filter.selected) { filter.onSelect(option.value) }
        }
        ActionMenu(listOf(MenuGroup(options)), onDismiss = { isOpen = false }, title = filter.title)
    }
}
