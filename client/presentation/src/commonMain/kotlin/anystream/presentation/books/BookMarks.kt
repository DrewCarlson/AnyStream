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
package anystream.presentation.books

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Marks the books and audiobooks of a list as finished, or forgets where the user was. */
data class BookMarks(
    val onChange: (bookId: MetadataId, isFinished: Boolean) -> Unit = { _, _ -> },
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
)

@Composable
internal fun produceBookMarks(client: AnyStreamClient): BookMarks {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    return BookMarks(
        onChange = { bookId, isFinished ->
            scope.launch {
                try {
                    client.library.setWatched(bookId, isFinished)
                    client.books.onChanged()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    message = "Couldn't save your change. Try again."
                }
            }
        },
        message = message,
        onMessageShown = { message = null },
    )
}
