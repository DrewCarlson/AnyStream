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
package anystream.state

import anystream.models.MediaItem
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TvShow
import anystream.models.UserMediaState
import anystream.models.api.TvShowsResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class LibraryTitlesTest {
    private val requests = mutableListOf<Pair<Int, Int>>()
    private var names = List(200) { "title $it" }
    private var beforeAnswer: suspend () -> Unit = {}

    private fun page(
        offset: Int,
        limit: Int,
        source: List<String> = names,
    ): LibraryPage<MediaItem> {
        val items = source.drop(offset).take(limit).map {
            MediaItem(MetadataId(it), it, overview = "", releaseDate = null, mediaLinks = emptyList(), mediaType = MediaType.MOVIE)
        }
        return LibraryPage(items, offset, source.size, items.associate { it.mediaId to UserMediaState() })
    }

    private val titles = LibraryTitles { offset, limit ->
        requests += offset to limit
        val source = names
        beforeAnswer()
        page(offset, limit, source)
    }

    private fun title(index: Int) = titles[index]?.contentTitle

    @Test
    fun loadsOnlyWhatIsVisible() =
        runTest {
            titles.refresh()
            assertEquals(200, titles.total)
            assertEquals("title 59", title(59))
            assertNull(title(60))

            titles.show(130..150)
            titles.show(135..155)
            assertEquals("title 150", title(150))
            assertNull(title(60))
            assertEquals(listOf(0 to 60, 120 to 60), requests)
            assertTrue(MetadataId("title 150") in titles.userStates)
        }

    @Test
    fun knowsWhatIsLoadedInTheOrderOfTheList() =
        runTest {
            titles.refresh()
            titles.show(130..150)
            titles.show(60..61)
            titles.show(190..199)
            assertEquals(names, titles.loaded.map { it.contentTitle })
        }

    @Test
    fun doesNotRequestAPageTwiceWhileItLoads() =
        runTest {
            titles.refresh()
            val answer = CompletableDeferred<Unit>()
            beforeAnswer = answer::await
            launch { titles.show(60..80) }
            runCurrent()
            launch { titles.show(70..90) }
            runCurrent()
            assertEquals(listOf(0 to 60, 60 to 60), requests)
            answer.complete(Unit)
        }

    @Test
    fun aRefreshReplacesTheVisiblePagesAndForgetsTheOthers() =
        runTest {
            titles.refresh()
            titles.show(60..130)
            val late = CompletableDeferred<Unit>()
            beforeAnswer = late::await
            launch { titles.show(125..190) }
            runCurrent()

            names = List(190) { "new $it" }
            beforeAnswer = {}
            titles.refresh()
            assertEquals(190, titles.total)
            assertEquals("new 189", title(189))
            assertNull(title(0))
            late.complete(Unit)
            runCurrent()
            assertEquals("new 185", title(185))
        }

    @Test
    fun recoversFromAFailure() =
        runTest {
            beforeAnswer = { error("offline") }
            titles.refresh()
            assertTrue(titles.hasFailed)
            assertNull(titles.total)

            beforeAnswer = {}
            titles.refresh()
            beforeAnswer = { error("offline") }
            titles.show(60..70)
            assertTrue(titles.hasFailed)
            assertEquals("title 0", title(0))

            beforeAnswer = {}
            titles.refresh()
            assertFalse(titles.hasFailed)
            assertEquals("title 60", title(60))
        }

    @Test
    fun asksOnceWhenNothingMatches() =
        runTest {
            names = emptyList()
            titles.refresh()
            assertEquals(0, titles.total)
            assertEquals(1, requests.size)
        }

    @Test
    fun readsPagesOfShows() {
        val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))
        val page = TvShowsResponse(listOf(show), emptyList(), total = 100).toPage(60)
        assertEquals(60 to 100, page.offset to page.total)
        // Older servers always send all shows.
        val all = TvShowsResponse(listOf(show), emptyList()).toPage(60)
        assertEquals(0 to 1, all.offset to all.total)
    }

    @Test
    fun acceptsAServerThatSendsEverything() =
        runTest {
            val titles = LibraryTitles { _, _ -> page(0, 200) }
            titles.refresh()
            assertEquals("title 199", titles[199]?.contentTitle)
            assertEquals(200, titles.total)
        }
}
