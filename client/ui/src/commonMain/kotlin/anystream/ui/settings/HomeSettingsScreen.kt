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
package anystream.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.api.HomeRow
import anystream.presentation.home.HomeRowChoice
import anystream.presentation.home.RECENTLY_ADDED_ROW
import anystream.presentation.home.kindLabel
import anystream.presentation.home.move
import anystream.presentation.home.toChoices
import anystream.presentation.home.toRows
import anystream.presentation.home.withDefaults
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.ui.components.ChoiceChip
import anystream.ui.components.ErrorState
import anystream.ui.components.MessageBar
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.theme.Space
import anystream.ui.util.bottomInset
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth

/** Which rows the home screen has, and in which order. Every change is applied at once. */
@Composable
internal fun HomeSettingsScreen(
    model: HomeSettingsScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        Column {
            ScreenHeader(title = "Home screen", onBackClick = onBackClick, modifier = Modifier.listWidth()) {
                if (model is HomeSettingsScreenModel.Loaded) {
                    RoundIconButton(
                        icon = Icons.Rounded.RestartAlt,
                        label = "Restore defaults",
                        onClick = { model.onReset?.invoke() },
                        isFilled = false,
                        isEnabled = model.onReset != null,
                        modifier = Modifier.padding(end = Space.xs),
                    )
                }
            }
            when (model) {
                HomeSettingsScreenModel.Loading -> StatusScreen()
                is HomeSettingsScreenModel.LoadingFailed -> ErrorState(model.message, model.onRetry)
                is HomeSettingsScreenModel.Loaded -> HomeRows(model.rows) { model.onRowsChange(it.toRows()) }
            }
        }
        if (model is HomeSettingsScreenModel.Loaded) {
            MessageBar(model.message, model.onMessageShown, Modifier.align(Alignment.BottomCenter).bottomInset())
        }
    }
}

@Composable
private fun HomeRows(
    serverRows: List<HomeRow>,
    onRowsChange: (List<HomeRowChoice>) -> Unit,
) {
    val rows = remember(serverRows) { serverRows.withDefaults().toChoices() }

    fun change(row: HomeRowChoice) = onRowsChange(rows.map { if (it.id == row.id) row else it })
    // The focus must not follow when another row becomes the first one.
    val initialId = remember { rows.firstOrNull()?.id }
    var movedId by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .listWidth()
            .bottomInset()
            .padding(bottom = Space.m),
    ) {
        SettingsGroup(title = "Rows", description = "Your home screen looks the same on all your devices.") {
            rows.forEachIndexed { index, row ->
                key(row.id) {
                    val place = remember { BringIntoViewRequester() }
                    LaunchedEffect(index) {
                        if (movedId != row.id) return@LaunchedEffect
                        // It is measured at its new place first.
                        withFrameNanos {}
                        place.bringIntoView()
                    }

                    fun move(step: Int) {
                        movedId = row.id
                        onRowsChange(rows.move(index, step))
                    }
                    Row(Modifier.bringIntoViewRequester(place), verticalAlignment = Alignment.CenterVertically) {
                        ToggleRow(
                            label = row.title,
                            description = null,
                            isChecked = !row.isHidden,
                            isEnabled = true,
                            onCheckedChange = { change(row.withShown(it)) },
                            isFirst = row.id == initialId,
                            modifier = Modifier.weight(1f),
                        )
                        RoundIconButton(
                            icon = Icons.Rounded.KeyboardArrowUp,
                            label = "Move ${row.title} up",
                            onClick = { move(-1) },
                            isFilled = false,
                            isEnabled = index > 0,
                        )
                        RoundIconButton(
                            icon = Icons.Rounded.KeyboardArrowDown,
                            label = "Move ${row.title} down",
                            onClick = { move(1) },
                            isFilled = false,
                            isEnabled = index < rows.lastIndex,
                        )
                        // The others can only be hidden.
                        if (row.isPinned) {
                            RoundIconButton(
                                icon = Icons.Rounded.Close,
                                label = "Remove ${row.title}",
                                onClick = { onRowsChange(rows - row) },
                                isFilled = false,
                            )
                        }
                    }
                    if (row.id == RECENTLY_ADDED_ROW && !row.isHidden) RecentKinds(row, onChange = ::change)
                }
            }
        }
    }
}

/** Which of the new titles are in their row. */
@Composable
private fun RecentKinds(
    row: HomeRowChoice,
    onChange: (HomeRowChoice) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        modifier = Modifier.fillMaxWidth().padding(start = Space.m, end = Space.m, bottom = Space.xs),
    ) {
        row.rows.forEach { kind ->
            ChoiceChip(
                label = kind.kindLabel,
                isSelected = !kind.isHidden,
                onClick = { onChange(row.withToggled(kind)) },
                modifier = Modifier.keepsFocus(),
            )
        }
    }
}
