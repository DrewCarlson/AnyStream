/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.ChoiceChip
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.TextSkeleton
import anystream.components.ToastLevel
import anystream.models.api.HomeRow
import anystream.presentation.home.HomeRowChoice
import anystream.presentation.home.RECENTLY_ADDED_ROW
import anystream.presentation.home.kindLabel
import anystream.presentation.home.move
import anystream.presentation.home.toChoices
import anystream.presentation.home.toRows
import anystream.presentation.home.withDefaults
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.settings.HomeSettingsScreenPresenter
import anystream.presentation.settings.HomeSettingsScreenProps
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggle
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

/** Which rows the home screen has, and in which order. Every change is applied at once. */
@Composable
fun HomeScreenSection() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val presenter = remember(client) { HomeSettingsScreenPresenter(client) }
    val model = presenter.model(HomeSettingsScreenProps)
    val loaded = model as? HomeSettingsScreenModel.Loaded
    LaunchedEffect(loaded?.message) {
        val message = loaded?.message ?: return@LaunchedEffect
        toaster.show(message, ToastLevel.Error)
        loaded.onMessageShown()
    }

    SettingsSection("Home screen", "Choose which rows to show and in what order. Applies to all your devices.") {
        when (model) {
            HomeSettingsScreenModel.Loading -> {
                Div({
                    attr("role", "status")
                    attr("aria-label", "Loading")
                }) { TextSkeleton(lines = 6) }
            }

            is HomeSettingsScreenModel.LoadingFailed -> {
                ErrorState(model.message.removeSuffix("."), body = null, onRetry = model.onRetry)
            }

            is HomeSettingsScreenModel.Loaded -> {
                HomeRows(model.rows) { model.onRowsChange(it.toRows()) }
                Button({
                    classes("as-btn-secondary", "as-home-rows-reset")
                    type(ButtonType.Button)
                    if (model.onReset == null) disabled()
                    onClick { model.onReset?.invoke() }
                }) { Text("Restore defaults") }
            }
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
    var pressedId by remember { mutableStateOf<String?>(null) }
    // Browsers take the focus from an element that moves.
    LaunchedEffect(rows) {
        pressedId?.let { (document.getElementById(it) as? HTMLElement)?.focus() }
        pressedId = null
    }
    Ul({
        classes("as-home-rows")
        if (rows.any(HomeRowChoice::isPinned)) classes("has-pinned")
    }) {
        rows.forEachIndexed { index, row ->
            key(row.id) {
                Li {
                    listOf(-1 to "up", 1 to "down").forEach { (step, direction) ->
                        val buttonId = "home-row-${row.id}-$direction"
                        val canMove = index + step in rows.indices
                        IconButton(
                            icon = "bi-chevron-$direction",
                            label = "Move ${row.title} $direction",
                            attrs = {
                                id(buttonId)
                                // It keeps the focus when the row arrives at the end.
                                attr("aria-disabled", (!canMove).toString())
                            },
                        ) {
                            if (canMove) {
                                pressedId = buttonId
                                onRowsChange(rows.move(index, step))
                            }
                        }
                    }
                    Label(attrs = { classes("as-setting-row") }) {
                        Span({ classes("as-setting-text", "as-setting-label") }) { Text(row.title) }
                        SettingsToggle(checked = !row.isHidden) { change(row.withShown(it)) }
                    }
                    // Only those that the user has added.
                    if (row.isPinned) {
                        IconButton("bi-x-lg", "Remove ${row.title}", attrs = { classes("as-home-row-remove") }) {
                            val others = rows - row
                            pressedId = others.getOrNull(index.coerceAtMost(others.lastIndex))?.let { "home-row-${it.id}-up" }
                            onRowsChange(others)
                        }
                    }
                }
                if (row.id == RECENTLY_ADDED_ROW && !row.isHidden) {
                    Li({ classes("as-chips") }) {
                        row.rows.forEach { kind ->
                            ChoiceChip(kind.kindLabel, isSelected = !kind.isHidden, onClick = { change(row.withToggled(kind)) })
                        }
                    }
                }
            }
        }
    }
}
