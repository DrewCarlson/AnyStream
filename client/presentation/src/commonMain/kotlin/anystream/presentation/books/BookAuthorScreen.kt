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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import anystream.client.AnyStreamClient
import anystream.models.api.BookAuthorResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.loadDetails
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

data class BookAuthorScreenProps(
    val name: String,
    val lastLoaded: LastLoaded = LastLoaded(),
)

/** The books and audiobooks of an author, from all libraries. */
data class BookAuthorScreenModel(
    val name: String,
    val state: MusicState<BookAuthorResponse>,
    val marks: BookMarks = BookMarks(),
) : ScreenModel

@SingleIn(AppScope::class)
@Inject
class BookAuthorScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<BookAuthorScreenProps, BookAuthorScreenModel> {
    @Composable
    override fun model(props: BookAuthorScreenProps): BookAuthorScreenModel {
        val revision by client.books.revision.collectAsState()
        return BookAuthorScreenModel(
            name = props.name,
            state = loadDetails(client, props.name, props.lastLoaded, { null }, revision) { client.books.getAuthor(props.name) },
            marks = produceBookMarks(client),
        )
    }
}

/** Like "3 books · 2 audiobooks". */
fun BookAuthorResponse.summary(): String =
    listOfNotNull(
        bookCountLabel(books.size).takeIf { books.isNotEmpty() },
        audiobooks.size.takeIf { it > 0 }?.let { if (it == 1) "1 audiobook" else "$it audiobooks" },
    ).joinToString(" · ")
