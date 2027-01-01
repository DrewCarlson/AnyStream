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
package anystream.presentation.library

import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.TvShowsResponse
import anystream.models.api.WatchlistItem
import anystream.models.api.WatchlistResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.MediaCardAction
import anystream.presentation.present
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred

private val shows = Library(LibraryId("shows"), MediaKind.TV, "Shows")
private val anime = Library(LibraryId("anime"), MediaKind.TV, "Anime")
private val music = Library(LibraryId("music"), MediaKind.MUSIC, "Music")
private val audiobooks = Library(LibraryId("audiobooks"), MediaKind.AUDIOBOOK, "Audiobooks")

private data class OnlyLibraryModel(
    val libraryId: LibraryId,
) : ScreenModel

private fun titles(total: Int): String = json.encodeToString(TvShowsResponse(listOf("a", "b", "c").map(::show), emptyList(), total = total))

class LibrariesScreenPresenterTest :
    FunSpec({
        test("every library shows its size and what was added last") {
            val server = FakeServer()
            server.libraries = listOf(shows, anime)
            server.bodies["/api/library/shows"] = { titles(total = 1204) }

            val presenter = LibrariesScreenPresenter(server.client())
            val props = LibrariesScreenProps()
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<LibrariesScreenModel> { model -> model.libraries.orEmpty().any { it.count != null } }
                val (first, second) = loaded.libraries.orEmpty()
                first.countLabel shouldBe "1,204 shows"
                first.coverIds.map { it.value } shouldBe listOf("a", "b", "c")
                // It can be opened without them.
                second shouldBe LibraryTileModel(anime)
                loaded.hasFailed shouldBe false
            }
        }

        test("stored libraries and the lists don't wait for the server") {
            val server = FakeServer(stored = listOf(shows, anime))
            val answer = CompletableDeferred<String>()
            server.bodies["/api/library"] = { answer.await() }

            val presenter = LibrariesScreenPresenter(server.client())
            val props = LibrariesScreenProps()
            present({ presenter.model(props) }) { models ->
                val stored = models.awaitModel<LibrariesScreenModel> { it.libraries != null }
                stored.libraries?.map { it.library } shouldBe listOf(shows, anime)
                stored.lists.map { it.list } shouldBe
                    listOf(LibraryList.WATCHLIST, LibraryList.PLAYLISTS, LibraryList.HISTORY)
            }
        }

        test("libraries that couldn't be loaded are loaded again on request") {
            val server = FakeServer()
            server.libraries = emptyList()
            val libraries = checkNotNull(server.bodies.remove("/api/library"))

            val presenter = LibrariesScreenPresenter(server.client())
            val props = LibrariesScreenProps()
            present({ presenter.model(props) }) { models ->
                val failed = models.awaitModel<LibrariesScreenModel> { it.hasFailed }
                failed.libraries shouldBe null
                server.bodies["/api/library"] = libraries
                failed.onRefresh()
                models.awaitModel<LibrariesScreenModel> { !it.hasFailed }.libraries shouldBe emptyList()
            }
        }

        test("a refresh that failed is reported when there are libraries") {
            val server = FakeServer()
            server.libraries = listOf(shows, anime)
            val presenter = LibrariesScreenPresenter(server.client())
            val props = LibrariesScreenProps()
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<LibrariesScreenModel> { it.libraries?.size == 2 }
                loaded.message shouldBe null
                server.bodies.remove("/api/library")
                loaded.onRefresh()
                val failed = models.awaitModel<LibrariesScreenModel> { it.message != null }
                failed.libraries?.size shouldBe 2
                failed.onMessageShown()
                models.awaitModel<LibrariesScreenModel> { it.message == null }
            }
        }

        test("the only library is shown itself and keeps its state") {
            val server = FakeServer(stored = listOf(shows))
            server.libraries = listOf(shows)
            val states = mutableSetOf<LastLoaded>()
            val props = LibrariesScreenProps { id, lastLoaded ->
                states += lastLoaded
                OnlyLibraryModel(id)
            }

            val presenter = LibrariesScreenPresenter(server.client())
            repeat(2) {
                present({ presenter.model(props) }) { models ->
                    models.awaitModel<LibrariesScreenModel> { it.onlyLibrary != null }.onlyLibrary shouldBe OnlyLibraryModel(shows.id)
                }
            }
            states.size shouldBe 1
            server.requests.none { it.url.encodedPath == "/api/library/shows" } shouldBe true
        }

        test("only lists that fit to the libraries are offered") {
            fun lists(
                vararg libraries: Library,
                newEpisodes: Int? = 0,
                canSave: Boolean = false,
                requests: Int? = null,
                hasLiveTv: Boolean = true,
            ) = libraryLists(libraries.toList(), newEpisodes, canSave, requests = requests, hasLiveTv = hasLiveTv).map { it.list }

            lists(music) shouldBe listOf(LibraryList.MUSIC_PLAYLISTS)
            lists(audiobooks, canSave = true) shouldBe listOf(LibraryList.PODCASTS, LibraryList.SAVED)
            lists(shows, music, audiobooks, canSave = true, requests = 0) shouldBe LibraryList.entries.toList()
            // Movies are in the calendar too.
            val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            lists(movies).first() shouldBe LibraryList.NEW_EPISODES
            // An older server doesn't tell of new episodes and has no live TV.
            lists(shows, newEpisodes = null, hasLiveTv = false) shouldBe
                listOf(LibraryList.WATCHLIST, LibraryList.PLAYLISTS, LibraryList.HISTORY)
        }

        test("the lists tell how many episodes are new and what is on the device") {
            val lists = libraryLists(listOf(shows), newEpisodes = 3, canSave = true, saved = "4 titles, 12.0 GB").associateBy { it.list }
            lists.getValue(LibraryList.NEW_EPISODES).run { badge to spokenBadge } shouldBe ("3" to "New episodes: 3")
            lists.getValue(LibraryList.SAVED).detail shouldBe "4 titles, 12.0 GB"
            libraryLists(listOf(shows), newEpisodes = 0, canSave = false).first().badge shouldBe null
        }

        test("a title leaves the watchlist at once") {
            val server = FakeServer()
            val watchlist = WatchlistResponse(listOf("a", "b").map { WatchlistItem(tvShow = show(it)) })
            val saved = CompletableDeferred<String>()
            server.bodies["/api/watchlist"] = { json.encodeToString(watchlist) }
            server.bodies["/api/watchlist/a"] = { saved.await() }

            val client = server.client()
            val presenter = WatchlistScreenPresenter(client)
            val props = WatchlistScreenProps(server.changes(client))
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<WatchlistScreenModel.Loaded>()
                loaded.cards.map { it.metadataId.value } shouldBe listOf("a", "b")
                val removal = loaded.cards
                    .first()
                    .actions
                    .filterIsInstance<MediaCardAction.SetInWatchlist>()
                    .single()
                loaded.onChange(removal)
                models.awaitModel<WatchlistScreenModel.Loaded> { it.cards.size == 1 }
            }
        }

        test("the watchlist of an older server is the one on the home screen") {
            fun home(
                watchlist: List<WatchlistItem>,
                isHidden: Boolean,
            ) = HomeResponse(
                currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
                recentlyAdded = RecentlyAdded(emptyMap(), emptyList()),
                popular = Popular(emptyMap(), emptyList()),
                watchlist = watchlist,
                layout = listOf(HomeRow(HomeRowType.WATCHLIST.id, isHidden = isHidden)),
            )
            val server = FakeServer()
            server.missing += "/api/watchlist"
            server.bodies["/api/home"] = { json.encodeToString(home(listOf(WatchlistItem(tvShow = show("a"))), isHidden = false)) }
            val presenter = WatchlistScreenPresenter(server.client())
            val props = WatchlistScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<WatchlistScreenModel.Loaded>()
                loaded.cards.map { it.metadataId.value } shouldBe listOf("a")
                loaded.isHiddenOnHome shouldBe false
                server.bodies["/api/home"] = { json.encodeToString(home(emptyList(), isHidden = true)) }
                loaded.onRefresh()
                models.awaitModel<WatchlistScreenModel.Loaded> { it.isHiddenOnHome }.cards shouldBe emptyList()
            }
        }
    })
