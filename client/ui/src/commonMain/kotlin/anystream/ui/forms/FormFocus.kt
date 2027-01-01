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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

/** Which main button is shown while something else takes the place of a form. */
internal enum class PartButton {
    /** Pressing an option is enough. */
    NONE,

    /** "Done", which leads back to the form. */
    DONE,

    /** The one of the form. */
    FORM,
}

/**
 * What takes the place of the fields for a while, like all options of one of them.
 *
 * @param title null for the one of the form.
 */
internal data class FormPart(
    val id: String,
    val title: String?,
    val button: PartButton,
    /** Of the button instead of "Done". */
    val doneText: String = "Done",
)

/** The place of a field in its form. */
internal data class FormRowPlace(
    val id: String,
    val index: Int,
)

/** What the fields and the [FormFrame] around them know of each other. */
@Stable
internal class FormFrameState {
    /** The field whose [part] is shown. */
    var openRow: String? by mutableStateOf(null)

    /** Set by the field itself with [FormPartEffect]. */
    var part: FormPart? by mutableStateOf(null)
    var onPartBack: () -> Unit = {}

    /** Null to do the same as [onPartBack]. */
    var onPartDone: (() -> Unit)? = null

    /** Of the button. Null to do the same as [onPartBack], which can keep what was entered. */
    var onPartCancel: (() -> Unit)? = null

    val focus = FormFocus()

    fun open(row: String) {
        openRow = row
    }

    /** The focus goes back to the field. */
    fun close() {
        focus.next = openRow
        openRow = null
    }
}

/** Outside of a [FormFrame] fields show everything in their place. */
internal val LocalFormFrame = compositionLocalOf<FormFrameState?> { null }

internal val LocalFormRow = compositionLocalOf<FormRowPlace?> { null }

/** Tells the frame what is shown instead of the form, as long as this is composed. */
@Composable
internal fun FormPartEffect(
    part: FormPart,
    onBack: () -> Unit,
    onDone: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
) {
    val frame = LocalFormFrame.current ?: return
    SideEffect {
        frame.part = part
        frame.onPartBack = onBack
        frame.onPartDone = onDone
        frame.onPartCancel = onCancel
    }
    DisposableEffect(frame, part.id) {
        onDispose { if (frame.part?.id == part.id) frame.part = null }
    }
}

/** Where the focus of a remote control or keyboard starts in a form, and where it goes back to. */
@Stable
internal class FormFocus {
    private class Element(
        val row: FormRowPlace?,
        val requester: FocusRequester,
    ) {
        var isChosen = false
    }

    private val elements = mutableListOf<Element>()
    private var last: Element? = null

    /** The main button, null while there is none. */
    var main: FocusRequester? = null

    /** The field that gets the focus next instead of the first one. */
    var next: String? = null

    /** Counts how often the focus was asked for without a new page of the form. */
    var requests: Int by mutableIntStateOf(0)
        private set

    /** Whether somebody without a keyboard has to see it as well, as something is wrong there. */
    var isForced = false
        private set

    fun request(
        row: String,
        isForced: Boolean = false,
    ) {
        next = row
        this.isForced = isForced
        requests += 1
    }

    fun register(
        row: FormRowPlace?,
        requester: FocusRequester,
    ): Any = Element(row, requester).also { elements += it }

    fun unregister(element: Any) {
        elements.remove(element)
        if (last === element) last = null
    }

    fun onChosen(
        element: Any,
        isChosen: Boolean,
    ) {
        (element as Element).isChosen = isChosen
    }

    fun onFocused(element: Any) {
        last = element as Element
    }

    /** The chosen option of the [next] or else the first field, or the first thing in it. False when nothing can have it. */
    fun start(): Boolean {
        val wanted = next
        next = null
        isForced = false
        val rows = elements.groupBy { it.row }.entries.sortedBy { it.key?.index ?: Int.MAX_VALUE }
        val sorted = rows.filter { it.key?.id == wanted && wanted != null } + rows
        return sorted.any { (_, fields) -> (fields.filter { it.isChosen } + fields).any { it.requestFocus() } }
    }

    /** From the buttons at the end back to where the user was. */
    fun returnToFields(): Boolean = last?.requestFocus() == true || start()

    /** False when there is no main button. */
    fun moveToButtons(): Boolean = main?.requestFocus(FocusDirection.Enter) == true

    private fun Element.requestFocus(): Boolean = requester.requestFocus(FocusDirection.Enter)
}

/**
 * Lets the focus start or return here when a form opens. Has to be in front of what makes it focusable.
 *
 * @param isChosen whether this is the present answer, which comes before all others of the same field.
 */
@Composable
internal fun Modifier.takesFormFocus(isChosen: Boolean = false): Modifier {
    val focus = LocalFormFrame.current?.focus ?: return this
    val row = LocalFormRow.current
    val requester = remember { FocusRequester() }
    val element = remember(focus, row) { focus.register(row, requester) }
    SideEffect { focus.onChosen(element, isChosen) }
    DisposableEffect(focus, element) { onDispose { focus.unregister(element) } }
    return focusRequester(requester).onFocusChanged { if (it.isFocused) focus.onFocused(element) }
}
