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
package anystream.components

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.models.api.HomeRow
import anystream.playerMediaLinkId
import anystream.presentation.home.RandomPlayer
import anystream.presentation.home.move
import anystream.presentation.home.rememberRandomPlayer
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

@Composable
fun HomeActions(
    rows: List<HomeRow>,
    onRowsChange: (List<HomeRow>) -> Unit,
    onPlaySomething: () -> Unit,
) {
    var isDialogOpen by remember { mutableStateOf(false) }
    Div({ classes("as-home-actions") }) {
        PlaySomethingButton(onPlaySomething)
        Button({
            classes("as-btn-ghost")
            type(ButtonType.Button)
            onClick { isDialogOpen = true }
        }) {
            I({ classes("bi", "bi-sliders") })
            Text("Customize")
        }
    }
    if (isDialogOpen) {
        Dialog("Rows of your home screen", onClose = { isDialogOpen = false }) {
            HomeRows(rows, onRowsChange)
            Div({ classes("as-home-rows-done") }) {
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Button)
                    onClick { isDialogOpen = false }
                }) { Text("Done") }
            }
        }
    }
}

@Composable
fun PlaySomethingButton(onClick: () -> Unit) {
    Button({
        classes("as-btn-ghost")
        type(ButtonType.Button)
        onClick { onClick() }
    }) {
        I({ classes("bi", "bi-shuffle") })
        Text("Play something")
    }
}

@Composable
fun rememberWebRandomPlayer(): RandomPlayer {
    val toaster = LocalToaster.current
    return rememberRandomPlayer(
        library = LocalAnyStreamClient.current.library,
        onPlay = { playerMediaLinkId.value = it },
        onMessage = { toaster.show(it) },
    )
}

/** Every change is applied at once. */
@Composable
private fun HomeRows(
    rows: List<HomeRow>,
    onRowsChange: (List<HomeRow>) -> Unit,
) {
    var pressedId by remember { mutableStateOf<String?>(null) }
    // Browsers take the focus from an element that moves.
    LaunchedEffect(rows) {
        pressedId?.let { (document.getElementById(it) as? HTMLElement)?.focus() }
        pressedId = null
    }
    Ul({ classes("as-home-rows") }) {
        rows.forEachIndexed { index, row ->
            key(row.id) {
                Li {
                    Label(attrs = { classes("form-check", "form-switch") }) {
                        Input(InputType.Checkbox) {
                            classes("form-check-input")
                            attr("role", "switch")
                            checked(!row.isHidden)
                            onInput { event ->
                                onRowsChange(rows.map { if (it.id == row.id) it.copy(isHidden = !event.value) else it })
                            }
                        }
                        Span({ classes("form-check-label") }) { Text(row.title) }
                    }
                    listOf(-1 to "up", 1 to "down").forEach { (step, direction) ->
                        val buttonId = "home-row-${row.id}-$direction"
                        val isEnabled = index + step in rows.indices
                        Button({
                            id(buttonId)
                            classes("as-btn-ghost")
                            type(ButtonType.Button)
                            attr("aria-label", "Move ${row.title} $direction")
                            attr("aria-disabled", (!isEnabled).toString())
                            onClick {
                                if (!isEnabled) return@onClick
                                pressedId = buttonId
                                onRowsChange(rows.move(index, step))
                            }
                        }) { I({ classes("bi", "bi-chevron-$direction") }) }
                    }
                }
            }
        }
    }
}
