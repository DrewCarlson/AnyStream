/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.presentation.audiobook

import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobooksResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.music.MusicState
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val library = Library(LibraryId("books"), MediaKind.AUDIOBOOK, "Books")
private val book = Audiobook(MetadataId("a"), "A", listOf("Author"), duration = 60.minutes, addedAt = Instant.fromEpochSeconds(0))

private fun AudiobookScreenModel.loaded() = (state as? MusicState.Loaded)?.content

class AudiobookScreenPresentersTest :
    FunSpec({
        test("a library is kept as the user left it") {
            val server = FakeServer(stored = listOf(library)).apply {
                bodies["/api/audiobooks/library/books"] = { json.encodeToString(AudiobooksResponse(listOf(book))) }
            }
            val presenter = AudiobookLibraryScreenPresenter(server.client())
            val sessions = AudiobookSessions()
            val props = AudiobookLibraryScreenProps(library.id, sessions = sessions)
            val byAuthor = AudiobookSelection(AudiobookView.AUTHORS)
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<AudiobookLibraryScreenModel> { it.state is MusicState.Loaded }
                (loaded.state as MusicState.Loaded).content.books shouldBe listOf(book)
                loaded.selection shouldBe AudiobookSelection()
                loaded.onSelectionChange(byAuthor)
                models.awaitModel<AudiobookLibraryScreenModel> { it.selection == byAuthor }
            }
            present({ presenter.model(props) }) { models ->
                models.awaitModel<AudiobookLibraryScreenModel>().selection shouldBe byAuthor
            }
        }

        test("a book is loaded again after it was marked as finished or played") {
            val path = "/api/audiobooks/a"
            val server = FakeServer().apply { bodies[path] = { json.encodeToString(AudiobookResponse(book, emptyList())) } }
            val presenter = AudiobookScreenPresenter(server.client())
            present({ presenter.model(AudiobookScreenProps(book.id)) }) { models ->
                val loaded = models.awaitModel<AudiobookScreenModel> { it.loaded() != null }
                val finished = AudiobookResponse(
                    book.copy(progress = AudiobookProgress(60.minutes, Instant.fromEpochSeconds(1), isFinished = true)),
                    emptyList(),
                )
                server.bodies["$path/state"] = { json.encodeToString(finished) }
                server.bodies[path] = { json.encodeToString(finished) }
                loaded.onFinishedChange(true)
                models.awaitModel<AudiobookScreenModel> {
                    it
                        .loaded()
                        ?.book
                        ?.progress
                        ?.isFinished == true
                }

                server.bodies[path] = { json.encodeToString(finished.copy(speed = 2f)) }
                loaded.onPlayed()
                models.awaitModel<AudiobookScreenModel> { it.loaded()?.speed == 2f }
            }
        }
    })
