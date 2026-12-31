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

import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookProgress
import anystream.models.api.Book
import anystream.models.api.CurrentlyWatching
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.MusicAlbum
import anystream.models.api.Popular
import anystream.models.api.ReadingProgress
import anystream.models.api.RecentlyAdded
import anystream.models.api.WatchlistItem
import anystream.music.LocalMusicPlayer
import anystream.music.MusicPlayer
import anystream.playerMediaLinkId
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.home.move
import anystream.presentation.media.WatchedChanges
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val RECENT = "Recently added shows"
private const val BECAUSE = "Because you watched something"

class HomeScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val player = MusicPlayer(server.client)
    private val router = FakeRouter()
    private val epoch = Instant.fromEpochSeconds(0)
    private val usualRows = HomeRowType.entries.map { HomeRow(it.id, it.title) }
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        player.stop()
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
    }

    private fun show(id: String) = TvShow(MetadataId(id), id, 1, "", firstAirDate = null, createdAt = epoch)

    private suspend fun openHome(
        rows: List<HomeRow> = usualRows,
        currentlyWatching: CurrentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
        recentShows: List<TvShow> = listOf(show("recent")),
        backdropIds: Set<MetadataId> = emptySet(),
        logoIds: Set<MetadataId> = emptySet(),
        userStates: Map<MetadataId, UserMediaState> = emptyMap(),
        recentAudiobooks: List<Audiobook> = emptyList(),
        audiobooks: List<Audiobook> = emptyList(),
        currentlyReading: List<Book> = emptyList(),
        playedAlbums: List<MusicAlbum> = emptyList(),
    ) {
        server.bodies["/api/library"] = json.encodeToString(listOf(Library(LibraryId("tv"), MediaKind.TV, "Shows")))
        val home = HomeResponse(
            currentlyWatching = currentlyWatching,
            recentlyAdded = RecentlyAdded(emptyMap(), recentShows),
            popular = Popular(emptyMap(), emptyList()),
            layout = rows,
            discovery = listOf(
                DiscoveryRow(HomeRowType.BECAUSE_YOU_WATCHED.id, BECAUSE, listOf(WatchlistItem(tvShow = show("similar")))),
            ).filter { recentShows.isNotEmpty() },
            backdropIds = backdropIds,
            logoIds = logoIds,
            userStates = userStates,
            recentAudiobooks = recentAudiobooks,
            audiobooks = audiobooks,
            currentlyReading = currentlyReading,
            playedAlbums = playedAlbums,
        )
        server.bodies["/api/home"] = json.encodeToString(home)
        val presenter = HomeScreenPresenter(server.client)
        val props = HomeScreenProps(WatchedChanges(server.client, MainScope()))
        composition = renderComposable(root) {
            FakeApp(server.client, router) {
                CompositionLocalProvider(LocalMusicPlayer provides player) { HomeScreen(presenter.model(props)) }
            }
        }
        waitUntil { root.querySelector(".as-home-content:not([role=status])") != null }
        settle()
    }

    private fun shelves() = root.all(".as-shelf h2").map { it.textContent }

    @Test
    fun rowsAreInTheOrderOfTheUser() =
        runTest {
            val place = usualRows.indexOfFirst { it.id == HomeRowType.BECAUSE_YOU_WATCHED.id }
            openHome(usualRows.move(place, -place))
            assertEquals(listOf<String?>(BECAUSE, RECENT), shelves())
            assertEquals(emptyList(), root.all(".as-home-content > button"))
        }

    @Test
    fun hiddenRowsAreNotShown() =
        runTest {
            openHome(usualRows.map { it.copy(isHidden = it.id == HomeRowType.RECENTLY_ADDED_TV.id) })
            assertEquals(listOf<String?>(BECAUSE), shelves())
        }

    @Test
    fun anOlderServerHasTheUsualRows() =
        runTest {
            openHome(rows = emptyList())
            // This suggestion has to be turned on.
            assertEquals(listOf<String?>(RECENT), shelves())
        }

    @Test
    fun theTitleOfARowLeadsToTheLibrary() =
        runTest {
            openHome()
            root.all(".as-section-link").single().click()
            assertEquals(listOf("/library/tv?sort=added"), router.opened)
        }

    @Test
    fun withoutAnyRowTheSettingsAreOffered() =
        runTest {
            openHome(usualRows.map { it.copy(isHidden = true) }, recentShows = emptyList())
            assertEquals(emptyList(), shelves())
            root.all(".as-empty-state button").single().click()
            assertEquals(listOf("/settings/home"), router.opened)
        }

    /** The first one was watched last. */
    private fun watching(vararg titles: String): CurrentlyWatching {
        val movies = titles.map { title ->
            Movie(
                id = MetadataId(title.lowercase()),
                title = title,
                overview = "",
                tmdbId = 1,
                imdbId = null,
                runtime = 100.minutes,
                releaseDate = null,
                createdAt = epoch,
                contentRating = null,
            )
        }
        val states = movies.mapIndexed { index, movie ->
            val updatedAt = epoch - index.minutes
            val file = MediaLinkId("file-${movie.id}")
            PlaybackState(PlaybackStateId(movie.id.value), file, movie.id, UserId("user"), 76.minutes, 100.minutes, epoch, updatedAt)
        }
        return CurrentlyWatching(states, movies.associateBy { PlaybackStateId(it.id.value) }, emptyMap(), emptyList())
    }

    @Test
    fun theOnlyTitleToContinueIsJustAtTheTop() =
        runTest {
            openHome(currentlyWatching = watching("Movie"))
            assertEquals("Movie", root.querySelector(".as-home-hero h2")?.textContent)
            assertEquals(listOf<String?>(RECENT), shelves())
        }

    @Test
    fun whatIsContinuedIsAlsoAtTheTop() =
        runTest {
            openHome(currentlyWatching = watching("Movie", "Other"))
            val hero = root.all(".as-home-hero").single()
            assertEquals("Movie", hero.querySelector("h2")?.textContent)
            assertEquals("Continue watching", hero.querySelector(".as-home-hero-reason")?.textContent)
            assertEquals("Continue watching", shelves().first())
            assertEquals("24 min left", root.querySelector(".as-poster-wide .as-poster-subtitle")?.textContent)

            hero.all("a").single().click()
            assertEquals(listOf("/media/movie"), router.opened)
            hero.all("button").single { it.textContent == "Resume" }.click()
            assertEquals(MediaLinkId("file-movie"), playerMediaLinkId.value)
        }

    @Test
    fun theTitleAtTheTopHasItsMenuAndLeavesAtOnce() =
        runTest {
            val states = mapOf(
                MetadataId("movie") to UserMediaState(progress = .76f),
                MetadataId("other") to UserMediaState(progress = .76f),
            )
            openHome(currentlyWatching = watching("Movie", "Other"), userStates = states)
            root.all(".as-home-hero-actions [aria-haspopup=menu]").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            assertEquals(
                listOf<String?>("Start over", "Mark as watched", "Mark as unwatched", "Remove from Continue watching"),
                root.all("[role=menuitem]").map { it.textContent },
            )
            server.bodies.remove("/api/home")
            root.all("[role=menuitem]").single { it.textContent == "Mark as unwatched" }.click()
            waitUntil { root.querySelector(".as-home-hero h2")?.textContent == "Other" }
            assertEquals("Other", root.querySelector(".as-home-hero h2")?.textContent)
            assertEquals(listOf<String?>(RECENT), shelves())
            waitUntil { "DELETE /api/media/movie/watched" in server.requests }
            assertTrue("DELETE /api/media/movie/watched" in server.requests)
        }

    @Test
    fun newAudiobooksHaveTheirOwnRow() =
        runTest {
            openHome(recentAudiobooks = listOf(Audiobook(MetadataId("book"), "Book", listOf("Author"), addedAt = epoch)))
            assertEquals(listOf<String?>(RECENT, "Recently added audiobooks"), shelves())
            assertTrue(root.all(".as-poster-square a[href='/audiobook/book']").isNotEmpty())
        }

    @Test
    fun musicAndBooksAreContinuedInTheirOwnRows() =
        runTest {
            val progress = AudiobookProgress(15.minutes, epoch + 1.minutes)
            openHome(
                currentlyWatching = watching("Movie", "Other"),
                audiobooks = listOf(Audiobook(MetadataId("heard"), "Heard", duration = 60.minutes, addedAt = epoch, progress = progress)),
                currentlyReading = listOf(
                    Book(MetadataId("read"), "Read", progress = ReadingProgress(position = 1, updatedAt = epoch + 2.minutes)),
                ),
                playedAlbums = listOf(MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")),
            )
            assertEquals(listOf<String?>("Continue watching", "Continue listening", "Continue reading", RECENT), shelves())
            val links = root.all(".as-shelf").take(3).map { shelf -> shelf.all(".as-poster-link").map { it.getAttribute("href") } }
            assertEquals(listOf("/media/movie", "/media/other"), links[0])
            assertEquals(listOf<String?>("/album/album"), links[1])
            assertEquals(listOf<String?>("/book/read", "/audiobook/heard"), links[2])
            assertTrue(root.all("[aria-label='Play Heard']").isNotEmpty())
        }

    @Test
    fun aShowThatWasAddedHasOnlyDetails() =
        runTest {
            openHome(backdropIds = setOf(MetadataId("recent")))
            val hero = root.all(".as-home-hero").single()
            assertEquals("Recently added", hero.querySelector(".as-home-hero-reason")?.textContent)
            assertEquals(emptyList(), hero.all("button"))
            assertEquals("Details", hero.all("a.as-btn-primary").single().textContent)
        }

    @Test
    fun aLogoIsAboveTheTitle() =
        runTest {
            val ids = setOf(MetadataId("recent"))
            openHome(backdropIds = ids)
            val name = root.all(".as-home-hero h2").single().textContent
            assertEquals(emptyList(), root.all(".as-title-logo"))
            composition?.dispose()
            openHome(backdropIds = ids, logoIds = ids)
            val logo = root.all(".as-home-hero .as-title-logo").single()
            assertEquals("true", logo.getAttribute("aria-hidden"))
            val image = logo.all("img").single()
            assertTrue(image.getAttribute("src").orEmpty().contains("/api/image/recent/logo.jpg"), image.getAttribute("src"))
            val title = logo.nextElementSibling!!
            assertEquals("H2" to name, title.tagName to title.textContent)
            // Its room stays, so that nothing moves.
            image.dispatchEvent(Event("error"))
            assertEquals(logo, root.all(".as-home-hero .as-title-logo").single())
        }

    @Test
    fun theTopbarGetsItsColorWhileScrolling() =
        runTest {
            val bar = document.createElement("div") as HTMLElement
            bar.className = "as-topbar"
            document.body!!.appendChild(bar)
            try {
                openHome()
                val content = root.querySelector(".as-home-content")!!

                fun colorAt(scrollTop: Int): String {
                    js("Object").defineProperty(content, "scrollTop", js("({ value: scrollTop, configurable: true })"))
                    content.dispatchEvent(Event("scroll"))
                    return bar.style.getPropertyValue("--as-scrolled")
                }
                assertEquals(listOf("0.01", "0.5", "1"), listOf(1, 50, 900).map(::colorAt))
                composition?.dispose()
                composition = null
                assertEquals("0", bar.style.getPropertyValue("--as-scrolled"))
            } finally {
                bar.remove()
            }
        }

    @Test
    fun nothingIsAtTheTopWithoutABackdrop() =
        runTest {
            openHome()
            assertNull(root.querySelector(".as-home-hero"))
        }
}
