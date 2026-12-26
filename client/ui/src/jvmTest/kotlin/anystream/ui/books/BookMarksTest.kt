/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.books

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobooksResponse
import anystream.models.api.Book
import anystream.models.api.BookAuthorResponse
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.api.ReadingProgress
import anystream.presentation.audiobook.AudiobookLibraryScreenModel
import anystream.presentation.books.BookAuthorScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.library.LibrariesScreenModel
import anystream.presentation.music.MusicState
import anystream.ui.ScreenFixture
import anystream.ui.media.LibrariesScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class BookMarksTest :
    FunSpec({
        test("a book that was started can be marked as read and as unread") {
            val changes = mutableListOf<Boolean>()

            fun open(progress: ReadingProgress?) =
                ScreenFixture(isTelevision = false) {
                    val file = BookFile(MediaLinkId("file"), BookFormat.PDF, "book.pdf")
                    val content = BookResponse(Book(MetadataId("book"), "Book", progress = progress), listOf(file))
                    BookScreen(
                        BookScreenModel(MusicState.Loaded(content), onFinishedChange = changes::add),
                        { _, _ -> },
                        { _, _ -> },
                        {},
                        {},
                    )
                }
            open(ReadingProgress(1, progress = 0.4f)).use { screen ->
                screen.names shouldContain "Mark as read"
                screen.click("More")
                screen.click("Mark as unread")
                changes shouldBe listOf(false)
            }
            open(progress = null).use { screen ->
                screen.click("More")
                screen.names shouldNotContain "Mark as unread"
            }
        }

        test("the audiobook in the player can't be marked, it would store its position again") {
            val books = listOf("Playing", "Other").map {
                Audiobook(MetadataId(it), it, duration = 60.minutes, addedAt = Instant.fromEpochSeconds(0))
            }
            val library = AudiobookLibraryScreenModel("Books", LibraryId("books"), state = MusicState.Loaded(AudiobooksResponse(books)))
            val author = BookAuthorScreenModel("Author", MusicState.Loaded(BookAuthorResponse("Author", audiobooks = books)))
            val playingId = books.first().id
            val screens = listOf<@Composable () -> Unit>(
                { LibrariesScreen(LibrariesScreenModel(onlyLibrary = library), playingId, {}, emptyFlow()) },
                { BookAuthorScreen(author, playingId, {}, {}, {}) },
            )
            screens.forEach { content ->
                ScreenFixture(isTelevision = false, content = content).use { screen ->
                    val withMenu = screen.nodes.filter { SemanticsActions.OnLongClick in it.config }
                    books.map { book -> withMenu.any { it.config.toString().contains(book.title) } } shouldBe listOf(false, true)
                }
            }
        }
    })
