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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.focusPage
import anystream.components.settings.focusInPlace
import anystream.components.settings.hasLostFocus
import kotlinx.coroutines.delay
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.seconds

/** Later, it has nothing to do with what was pressed. */
private val FOCUS_WAIT = 10.seconds

/** Where something was done in a list, so that this row or the next one can get the focus. */
internal class RowFocus<K : Any> {
    /** Whose children are the rows. */
    var list: HTMLElement? = null
    internal var changed by mutableStateOf<Changed<K>?>(null)
        private set

    internal var keys = emptyList<K>()

    fun note(key: K) {
        changed = Changed(key, keys.indexOf(key).coerceAtLeast(0))
    }

    internal fun forget() {
        changed = null
    }

    /** Somebody can need longer for a dialog, the row is only forgotten some time after [release]. */
    internal var isHeld by mutableStateOf(false)
        private set

    fun hold() {
        isHeld = true
    }

    fun release() {
        isHeld = false
    }

    internal class Changed<K>(
        val key: K,
        val index: Int,
    )
}

/**
 * The button that was pressed is gone with its row, or can't be used for a moment. The row can also go later.
 *
 * @param keys of the rows, null until they are loaded
 */
@Composable
internal fun <K : Any> rememberRowFocus(
    keys: List<K>?,
    isBusy: (K) -> Boolean,
): RowFocus<K> {
    val focus = remember { RowFocus<K>() }
    focus.keys = keys.orEmpty()
    val changed = focus.changed
    val isWaiting = changed != null && isBusy(changed.key)
    LaunchedEffect(changed, keys, isWaiting) {
        if (changed == null || keys == null || isWaiting || !hasLostFocus) return@LaunchedEffect
        val index = keys.indexOf(changed.key)
        val rows = focus.list?.takeIf { keys.isNotEmpty() }?.children
        val next = rows?.item(if (index >= 0) index else minOf(changed.index, keys.lastIndex))
        if (next == null) focusPage() else next.unsafeCast<HTMLElement>().focusInPlace()
    }
    LaunchedEffect(changed, focus.isHeld) {
        if (focus.isHeld) return@LaunchedEffect
        delay(FOCUS_WAIT)
        focus.forget()
    }
    return focus
}
