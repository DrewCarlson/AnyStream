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
package anystream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.presentation.library.LibrariesScreenModel
import anystream.presentation.library.LibraryList
import anystream.presentation.library.LibraryListModel
import anystream.presentation.library.LibraryTileModel
import anystream.presentation.library.WatchlistScreenModel
import anystream.routing.Routes
import anystream.ui.media.LibrariesScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.WatchlistScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Duration.Companion.seconds

internal val otherLibraries = listOf(
    Library(LibraryId("music"), MediaKind.MUSIC, "Music"),
    Library(LibraryId("books"), MediaKind.BOOK, "Books"),
)

internal val librariesModel = LibrariesScreenModel(
    libraries = listOf(
        LibraryTileModel(libraryModel.library, count = 60, coverIds = listOf("a", "b", "c").map(::MetadataId)),
        LibraryTileModel(otherLibraries[0], count = 1, coverIds = listOf(MetadataId("d"))),
        LibraryTileModel(otherLibraries[1]),
    ),
    lists = LibraryList.entries.map { list ->
        when (list) {
            LibraryList.NEW_EPISODES -> LibraryListModel(list, badge = "3", spokenBadge = "New episodes: 3")
            LibraryList.SAVED -> LibraryListModel(list, detail = "4 titles, 12.0 GB")
            else -> LibraryListModel(list)
        }
    },
)

private fun isFirstTitle(name: String): Boolean = name == "Film 1" || name.startsWith("Film 1,")

class LibrariesScreenTest :
    FunSpec({
        test("libraries come first, with the lists below them") {
            val opened = mutableListOf<Routes>()
            ScreenFixture { LibrariesScreen(librariesModel, null, { opened += it }, emptyFlow()) }.use { screen ->
                screen.focused shouldBe "Movies"
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(Routes.Library(libraryModel.library.id))
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Music"
                screen.moveTo("Saved", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                opened.last() shouldBe Routes.Saved
            }
        }

        test("the lists stay in reach when the libraries can't be loaded") {
            var refreshes = 0
            val opened = mutableListOf<Routes>()
            val model = librariesModel.copy(libraries = null, hasFailed = true, onRefresh = { refreshes += 1 })
            ScreenFixture { LibrariesScreen(model, null, { opened += it }, emptyFlow()) }.use { screen ->
                screen.focused shouldBe "Try again"
                screen.press(Key.DirectionCenter)
                refreshes shouldBe 1
                screen.click("Saved")
                opened shouldBe listOf(Routes.Saved)
            }
        }

        test("the focus returns to the link that was opened") {
            val model = librariesModel.copy(onlyLibrary = libraryModel)
            ScreenFixture(
                screens = mapOf(
                    "library" to { LibrariesScreen(model, null, {}, emptyFlow()) },
                    "watchlist" to { WatchlistScreen(WatchlistScreenModel.Loaded(emptyList()), {}, {}, {}) },
                ),
            ).use { screen ->
                screen.press(Key.DirectionUp)
                screen.moveTo("Watchlist", Key.DirectionRight)
                screen.open("watchlist")
                screen.open("library")
                screen.focused shouldBe "Watchlist"
            }
        }

        test("the only library is shown at once, with the lists above its titles") {
            val opened = mutableListOf<Routes>()
            val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
            val model = librariesModel.copy(onlyLibrary = libraryModel)
            ScreenFixture { LibrariesScreen(model, null, { opened += it }, requests) }.use { screen ->
                screen.focused shouldStartWith "Film 1"
                screen.press(Key.DirectionDown, times = 6)
                screen.names.none(::isFirstTitle) shouldBe true
                requests.tryEmit(Unit)
                screen.advance(2.seconds)
                screen.names.any(::isFirstTitle) shouldBe true
                screen.click("Watchlist")
                opened shouldBe listOf(Routes.Watchlist)
            }
        }

        test("the name of a library leads to the others") {
            val opened = mutableListOf<LibraryId>()
            ScreenFixture {
                LibraryScreen(
                    model = libraryModel,
                    onMediaClick = {},
                    onPlayMediaClick = {},
                    onBackClick = {},
                    libraries = listOf(libraryModel.library) + otherLibraries,
                    onSwitchLibrary = { opened += it },
                )
            }.use { screen ->
                screen.click("Movies")
                screen.focused shouldBe "Movies"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(LibraryId("music"))
                screen.names shouldNotContain "Books"
            }
        }

        test("a filter that is active can be removed above the titles") {
            var query by mutableStateOf(LibraryQuery(decade = 1990))
            ScreenFixture {
                LibraryScreen(libraryModel.copy(query = query, onQueryChange = { query = it }), {}, {}, {})
            }.use { screen ->
                screen.names shouldContain "Remove filter 1990s"
                screen.click("Remove filter 1990s")
                query shouldBe LibraryQuery()
                screen.names shouldNotContain "Remove filter 1990s"
            }
        }
    })
