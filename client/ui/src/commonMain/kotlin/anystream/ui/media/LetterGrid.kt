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
package anystream.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.presentation.library.Paging
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin

/**
 * A [grid] with letters at its side that lead to the titles starting with them.
 *
 * @param selection starts at the top when it changes.
 * @param letters the place of the first title of each letter, without any there is only the grid. Null keeps their room free.
 * @param onJumpTo has to load the items up to this place.
 * @param headerCount how many items of the grid are above the titles.
 */
@Composable
internal fun WithLetters(
    selection: Any,
    letters: Map<String, Int>?,
    onJumpTo: (offset: Int) -> Unit,
    itemCount: Int,
    paging: Paging,
    modifier: Modifier = Modifier,
    headerCount: Int = 0,
    grid: @Composable (state: LazyGridState, modifier: Modifier) -> Unit,
) {
    val state = key(selection) { rememberLazyGridState() }
    var target by remember(state) { mutableStateOf<Int?>(null) }
    // Paging still tells about the last failure when the target is chosen.
    var hadFailedBefore by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state, target, itemCount, paging) {
        val index = target ?: return@LaunchedEffect
        if (paging != Paging.FAILED) hadFailedBefore = false
        if (index < itemCount || paging == Paging.COMPLETE) {
            state.scrollToItem(headerCount + index.coerceIn(0, (itemCount - 1).coerceAtLeast(0)))
            target = null
        } else if (paging == Paging.FAILED && !hadFailedBefore) {
            target = null
        }
    }
    Row(modifier.fillMaxSize()) {
        grid(state, Modifier.weight(1f))
        if (letters == null || letters.size > 1) {
            LetterColumn(letters) { offset ->
                if (offset >= itemCount) onJumpTo(offset)
                hadFailedBefore = paging == Paging.FAILED
                target = offset
            }
        }
    }
}

private val COLUMN_WIDTH = 40.dp

/** What the letters take from the width of the grid. The edge of a TV can be out of sight. */
internal val lettersWidth: Dp
    @Composable get() = COLUMN_WIDTH + screenEndMargin - screenMargin

/** @param letters null while they aren't known, they only appear then. */
@Composable
private fun LetterColumn(
    letters: Map<String, Int>?,
    onSelect: (offset: Int) -> Unit,
) {
    Box(Modifier.width(lettersWidth).fillMaxHeight()) {
        val enter = if (prefersReducedMotion()) EnterTransition.None else fadeIn()
        AnimatedVisibility(visible = letters != null, enter = enter, exit = ExitTransition.None) {
            Letters(letters.orEmpty(), onSelect, Modifier.width(COLUMN_WIDTH))
        }
    }
}

@Composable
private fun Letters(
    letters: Map<String, Int>,
    onSelect: (offset: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .focusGroup()
            .verticalScroll(rememberScrollState())
            .padding(top = Space.xs, bottom = Space.xs + navigationBarHeight()),
        verticalArrangement = Arrangement.Center,
    ) {
        letters.forEach { (letter, offset) ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 24.dp)
                    .focusShape(Corners.full)
                    .clickable(role = Role.Button) { onSelect(offset) }
                    .semantics { contentDescription = "Jump to $letter" },
            ) {
                Text(
                    text = letter,
                    style = MaterialTheme.typography.labelMedium,
                    color = SecondaryLabelColor,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
    }
}
