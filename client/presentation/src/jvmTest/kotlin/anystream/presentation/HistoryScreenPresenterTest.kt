/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation

import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.HistoryEntry
import anystream.models.api.HistoryResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.history.HistoryScreenPresenter
import anystream.presentation.history.HistoryScreenProps
import anystream.presentation.history.details
import anystream.presentation.history.groupByDay
import anystream.presentation.history.heading
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val HISTORY = "/api/history"

class HistoryScreenPresenterTest :
    FunSpec({
        fun entry(
            id: Int,
            startedAt: String = "2026-01-10T12:00:00Z",
        ) = HistoryEntry(id, "Movie $id", startedAt = Instant.parse(startedAt), watched = 5.minutes)

        fun page(
            vararg ids: Int,
            next: String? = null,
        ) = json.encodeToString(HistoryResponse(ids.map { entry(it) }, next))

        fun HistoryScreenModel.ids() = entries?.map { it.id }

        test("older entries follow, also after a failure") {
            val server = FakeServer()
            val presenter = HistoryScreenPresenter(server.client())
            present({ presenter.model(HistoryScreenProps()) }) { models ->
                val failed = models.awaitModel<HistoryScreenModel> { it.hasFailedToLoad && !it.isLoading }
                failed.entries shouldBe null
                server.bodies[HISTORY] = { page(4, 3, next = "3") }
                failed.onRetry()
                val first = models.awaitModel<HistoryScreenModel> { it.entries != null && !it.isLoading }
                first.hasMore shouldBe true

                server.bodies.remove(HISTORY)
                first.onLoadMore()
                val refused = models.awaitModel<HistoryScreenModel> { it.hasFailedToLoad && !it.isLoading }
                refused.ids() shouldBe listOf(4, 3)
                server.bodies[HISTORY] = { page(2) }
                refused.onRetry()
                models.awaitModel<HistoryScreenModel> { it.ids() == listOf(4, 3, 2) }.hasMore shouldBe false
            }
            server.requests
                .last()
                .url.parameters["cursor"] shouldBe "3"
        }

        test("a removed entry disappears at once and returns when that failed") {
            val server = FakeServer()
            server.bodies[HISTORY] = { page(2, 1) }
            val presenter = HistoryScreenPresenter(server.client())
            present({ presenter.model(HistoryScreenProps()) }) { models ->
                val loaded = models.awaitModel<HistoryScreenModel> { it.entries?.size == 2 }
                val answer = CompletableDeferred<Unit>()
                server.bodies["$HISTORY/2"] = {
                    answer.await()
                    error("No connection")
                }
                loaded.onDelete(entry(2))
                models.awaitModel<HistoryScreenModel> { it.ids() == listOf(1) }.hasFailedToDelete shouldBe false
                answer.complete(Unit)
                models.awaitModel<HistoryScreenModel> { it.hasFailedToDelete && it.entries?.size == 2 }

                // Already deleted on another device.
                server.missing += "$HISTORY/1"
                loaded.onDelete(entry(1))
                models.awaitModel<HistoryScreenModel> { it.ids() == listOf(2) && !it.hasFailedToDelete }
            }
        }

        test("a page that was requested before doesn't bring a removed entry back") {
            val server = FakeServer()
            server.bodies[HISTORY] = { page(3, 2, next = "2") }
            server.bodies["$HISTORY/3"] = { "" }
            val presenter = HistoryScreenPresenter(server.client())
            val lastLoaded = LastLoaded()
            present({ presenter.model(HistoryScreenProps(lastLoaded)) }) { models ->
                models.awaitModel<HistoryScreenModel> { it.entries?.size == 2 && !it.isLoading }
            }
            val answer = CompletableDeferred<Unit>()
            server.bodies[HISTORY] = {
                answer.await()
                page(3, 2, 1)
            }
            // Returning to the screen shows what was there.
            present({ presenter.model(HistoryScreenProps(lastLoaded)) }) { models ->
                models.awaitModel<HistoryScreenModel> { it.ids() == listOf(3, 2) && it.isLoading }.onDelete(entry(3))
                answer.complete(Unit)
                models.awaitModel<HistoryScreenModel> { !it.isLoading }.ids() shouldBe listOf(2, 1)
            }
        }

        test("everything is removed at once") {
            val server = FakeServer()
            server.bodies[HISTORY] = { page(2, 1, next = "1") }
            val presenter = HistoryScreenPresenter(server.client())
            present({ presenter.model(HistoryScreenProps()) }) { models ->
                models.awaitModel<HistoryScreenModel> { it.entries?.size == 2 && !it.isLoading }.onDeleteAll()
                models.awaitModel<HistoryScreenModel> { it.entries?.isEmpty() == true }.hasMore shouldBe false
            }
            server.requests.count { it.method == HttpMethod.Delete } shouldBe 1
        }

        test("the music that was played is only forgotten where there is music") {
            val server = FakeServer()
            server.bodies[HISTORY] = { page(1) }
            val client = server.client()
            val presenter = HistoryScreenPresenter(client)
            present({ presenter.model(HistoryScreenProps()) }) { models ->
                models.awaitModel<HistoryScreenModel> { it.entries != null }.onClearListens shouldBe null
                server.libraries = listOf(Library(LibraryId("music"), MediaKind.MUSIC, "Music"))
                client.library.getLibraries()
                models.awaitModel<HistoryScreenModel> { it.onClearListens != null }.onClearListens!!()
                models.awaitModel<HistoryScreenModel> { it.hasFailedToDelete }.areListensCleared shouldBe false
                server.bodies["/api/music/listens"] = { "" }
                models.awaitModel<HistoryScreenModel>().onClearListens!!()
                models.awaitModel<HistoryScreenModel> { it.areListensCleared }.ids() shouldBe listOf(1)
            }
        }

        test("entries tell what was watched and when") {
            entry(1).run { heading to details } shouldBe ("Movie 1" to "5 min")
            val episode = entry(1).copy(
                title = "Pilot",
                showTitle = "Show",
                season = 0,
                episode = 1,
                lastEpisode = 2,
                watched = 80.minutes + 30.seconds,
                isComplete = true,
            )
            episode.run { heading to details } shouldBe ("Show" to "S0 · E1–E2 · Pilot · 1 hr 20 min · Finished")
            entry(1).copy(title = "").heading shouldBe "Unknown title"

            val entries = listOf(
                entry(4, "2026-01-10T00:30:00Z"),
                entry(3, "2026-01-09T23:30:00Z"),
                entry(2, "2026-01-08T23:30:00Z"),
                entry(1, "2025-12-31T12:00:00Z"),
            )
            val days = entries.groupByDay(Instant.parse("2026-01-10T01:00:00Z"), TimeZoneContext.System.get("UTC+1"))
            days.mapValues { (_, day) -> day.map { it.id } } shouldBe
                mapOf("Today" to listOf(4, 3), "Yesterday" to listOf(2), "Dec 31, 2025" to listOf(1))
        }
    })
