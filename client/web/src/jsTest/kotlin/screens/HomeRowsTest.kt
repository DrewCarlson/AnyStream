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
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TvShow
import anystream.models.api.CurrentlyWatching
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeLayout
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.Popular
import anystream.models.api.RandomTitle
import anystream.models.api.RecentlyAdded
import anystream.models.api.WatchlistItem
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
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

private const val RECENT = "Recently added TV"
private const val BECAUSE = "Because You Watched Something"

class HomeRowsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()

    /** Without those between the two that have titles. */
    private val usualRows = HomeRowType.entries
        .filterNot { it.ordinal in HomeRowType.RECENTLY_ADDED_TV.ordinal + 1..<HomeRowType.BECAUSE_YOU_WATCHED.ordinal }
        .map { HomeRow(it.id, it.title) }
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
    }

    private fun show(id: String) = TvShow(MetadataId(id), id, 1, "", firstAirDate = null, createdAt = Instant.fromEpochSeconds(0))

    private fun answerHome(rows: List<HomeRow>) {
        val home = HomeResponse(
            currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
            recentlyAdded = RecentlyAdded(emptyMap(), listOf(show("recent"))),
            popular = Popular(emptyMap(), emptyList()),
            layout = rows,
            discovery = listOf(
                DiscoveryRow(HomeRowType.BECAUSE_YOU_WATCHED.id, BECAUSE, listOf(WatchlistItem(tvShow = show("similar")))),
            ),
        )
        server.bodies["/api/home"] = json.encodeToString(home)
    }

    private suspend fun openHome(rows: List<HomeRow>) {
        server.bodies["/api/library"] = "[]"
        answerHome(rows)
        val presenter = HomeScreenPresenter(server.client)
        val props = HomeScreenProps(WatchedChanges(server.client, MainScope()))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { HomeScreen(presenter.model(props)) } }
        waitUntil { shelves().size == 2 }
        settle()
    }

    private fun shelves() = root.all(".as-shelf h2").map { it.textContent }

    private fun buttons(text: String): List<HTMLElement> = root.all("button").filter { it.textContent == text }

    @Test
    fun rowsAreMovedAndHiddenInADialog() =
        runTest {
            openHome(usualRows)
            assertEquals(listOf(RECENT, BECAUSE), shelves())
            buttons("Customize").single().click()
            waitUntil { root.all("dialog").isNotEmpty() }

            val place = usualRows.indexOfFirst { it.id == HomeRowType.BECAUSE_YOU_WATCHED.id }
            val moved = usualRows.move(place, -1)
            answerHome(moved)
            val label = "Move ${usualRows[place].title} up"
            root.all("[aria-label='$label']").single().click()
            waitUntil { shelves() == listOf(BECAUSE, RECENT) }
            settle()
            assertEquals(listOf(BECAUSE, RECENT), shelves())
            assertEquals(label, document.activeElement?.getAttribute("aria-label"))
            assertEquals(HomeLayout(moved), json.decodeFromString<HomeLayout>(server.changes.single()))

            val hidden = moved.map { if (it.id == HomeRowType.RECENTLY_ADDED_TV.id) it.copy(isHidden = true) else it }
            answerHome(hidden)
            root.all("dialog input")[place].click()
            waitUntil { shelves() == listOf(BECAUSE) }
            settle()
            assertEquals(listOf(BECAUSE), shelves())
            assertEquals(HomeLayout(hidden), json.decodeFromString<HomeLayout>(server.changes.last()))
        }

    @Test
    fun somethingIsPlayedOrTheReasonIsShown() =
        runTest {
            openHome(usualRows)
            server.bodies["/api/home/random"] = json.encodeToString(RandomTitle())
            buttons("Play something").single().click()
            val message = "There is nothing left that you haven't watched."
            waitUntil { message in root.textContent.orEmpty() }
            assertEquals(true, message in root.textContent.orEmpty())

            server.bodies["/api/home/random"] = json.encodeToString(RandomTitle(MetadataId("a"), MediaLinkId("file"), "a"))
            buttons("Play something").single().click()
            waitUntil { playerMediaLinkId.value != null }
            assertEquals(MediaLinkId("file"), playerMediaLinkId.value)
        }

    @Test
    fun anOlderServerHasNoRowsToChange() =
        runTest {
            openHome(emptyList())
            // It doesn't send suggestions either, but their row has a usual place.
            assertEquals(listOf(RECENT, BECAUSE), shelves())
            assertEquals(emptyList(), buttons("Customize"))
        }
}
