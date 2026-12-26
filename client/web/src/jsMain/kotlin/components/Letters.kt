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
package anystream.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import anystream.LocalAnyStreamClient
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MIN_LETTER_TITLES
import anystream.presentation.core.latest
import anystream.state.LibraryTitles
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.Text

/**
 * The [grid] of [titles] with letters at its side that lead to the titles starting with them.
 *
 * @param query null when something else than titles is listed.
 */
@Composable
internal fun WithLetters(
    libraryId: LibraryId,
    query: LibraryQuery?,
    titles: LibraryTitles<*>,
    grid: @Composable () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val isUseful = query?.sort == LibrarySort.TITLE && (titles.total ?: 0) >= MIN_LETTER_TITLES
    val request = if (query != null && isUseful) client.library.letters(libraryId, query) else null
    // Older servers don't have them.
    LaunchedEffect(request, titles.loads) {
        try {
            request?.refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The grid also works without them.
        }
    }
    val letters = request?.latest().orEmpty()
    Div({ classes("as-letter-grid") }) {
        grid()
        if (letters.size > 1) Letters(letters) { titles.jumpTarget = it }
    }
}

@Composable
private fun Letters(
    letters: Map<String, Int>,
    onSelect: (index: Int) -> Unit,
) {
    Nav({
        classes("as-letters")
        attr("aria-label", "Jump to a letter")
    }) {
        letters.forEach { (letter, index) ->
            Button({
                attr("type", "button")
                attr("aria-label", "Jump to $letter")
                onClick { onSelect(index) }
            }) { Text(letter) }
        }
    }
}
