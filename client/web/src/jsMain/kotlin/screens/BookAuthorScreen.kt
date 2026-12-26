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
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.MediaShelf
import anystream.components.media.MediaBackButton
import anystream.components.media.PersonImage
import anystream.components.rememberContextMenuState
import anystream.models.Person
import anystream.models.api.BookAuthorResponse
import anystream.presentation.books.BookAuthorScreenModel
import anystream.presentation.books.summary
import anystream.state.WatchWording
import anystream.state.audiobookStates
import anystream.state.bookStates
import anystream.state.rememberWatchStates
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Text

@Composable
internal fun BookAuthorScreen(model: BookAuthorScreenModel) = MusicPage(model.state, "author") { AuthorPage(it) }

@Composable
private fun AuthorPage(author: BookAuthorResponse) {
    val client = LocalAnyStreamClient.current
    val menu = rememberContextMenuState()
    val states = rememberWatchStates(
        states = remember(author) { author.books.bookStates() + author.audiobooks.audiobookStates() },
        load = author,
        onChanged = client.books::onChanged,
        wording = WatchWording.BOOKS,
    )
    val about = author.about
    Section({ classes("as-media-hero") }) {
        MediaBackButton()
        Div({ classes("as-person-header") }) {
            if (about?.hasPicture == true) PersonImage(Person(about.id, about.name, tmdbId = null), imageType = "authors")
            Div {
                H1 { Text(author.name) }
                P({ classes("as-media-muted") }) { Text(author.summary()) }
            }
        }
        about?.biography?.ifEmpty { null }?.let { P({ classes("as-media-overview", "as-book-description") }) { Text(it) } }
    }
    MediaShelf("Books", author.books, key = { it.id.value }) { BookCard(it, menu, states) }
    MediaShelf("Audiobooks", author.audiobooks, key = { it.id.value }) { AudiobookCard(it, menu, states = states) }
    menu.Render()
}
