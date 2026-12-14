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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import anystream.LocalAnyStreamClient
import anystream.presentation.player.StillWatching
import kotlinx.browser.document
import org.w3c.dom.events.Event

private val INPUT_EVENTS = listOf("keydown", "pointerdown", "pointermove", "wheel")

/** Browsers also report a mouse that rests when something below it has changed. */
private val Event.isFromRestingMouse: Boolean
    get() = type == "pointermove" && asDynamic().movementX == 0 && asDynamic().movementY == 0

/** Tells [stillWatching] what the user does anywhere on the page, and with the player from other devices. */
@Composable
internal fun WatchInput(stillWatching: StillWatching) {
    val together = LocalAnyStreamClient.current.together
    LaunchedEffect(stillWatching) { together.commands.collect { stillWatching.onInput() } }
    DisposableEffect(stillWatching) {
        val listener: (Event) -> Unit = { if (!it.isFromRestingMouse) stillWatching.onInput() }
        // Some dialogs keep the keys for themselves.
        INPUT_EVENTS.forEach { document.addEventListener(it, listener, true) }
        onDispose { INPUT_EVENTS.forEach { document.removeEventListener(it, listener, true) } }
    }
}
