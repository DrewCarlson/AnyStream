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
package anystream.presentation.server

import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PrepareVersionsBody
import anystream.models.api.PreparedVersionView
import anystream.models.api.PreparedVersionsResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.StateFlow

private const val VERSIONS = "/api/prepared-versions"

class OptimizedPresentationTest :
    FunSpec({
        val best = VideoQuality(2160, 40_000_000)
        val usual = VideoQuality(1080, 8_000_000)
        val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
        val shows = Library(LibraryId("shows"), MediaKind.TV, "TV Shows")
        val songs = Library(LibraryId("music"), MediaKind.MUSIC, "Music")

        fun version(
            id: Int,
            state: PreparedVersionState,
        ) = PreparedVersionView(
            id = id,
            title = "Movie $id",
            quality = usual,
            state = state,
            problem = "No space".takeIf { state == PreparedVersionState.FAILED },
        )

        /** Answers like the server does, with what is in [versions] at that time. */
        fun server(versions: MutableList<PreparedVersionView>) =
            FakeServer(stored = listOf(songs, movies, shows)).apply {
                libraries = listOf(songs, movies, shows)
                bodies[VERSIONS] = {
                    val request = requests.last { it.url.encodedPath == VERSIONS }
                    if (request.method == HttpMethod.Post) {
                        """{"added":2}"""
                    } else {
                        val parameters = request.url.parameters
                        val state = parameters["state"]
                        val found = versions.filter { state == null || it.state?.name == state }
                        json.encodeToString(
                            PreparedVersionsResponse(
                                versions = found.drop(parameters["offset"]?.toInt() ?: 0).take(parameters["limit"]?.toInt() ?: 0),
                                total = found.size,
                                counts = versions.groupingBy { it.state?.name.orEmpty() }.eachCount(),
                                usedBytes = 41_000_000_000,
                                maxBytes = 100_000_000_000,
                                qualities = listOf(best, usual),
                            ),
                        )
                    }
                }
            }

        fun FakeServer.open(block: suspend (StateFlow<Any>) -> Unit) {
            val client = client()
            session.writePermissions(setOf(Permission.ManageCollection))
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(OverviewPage.OPTIMIZED)
            present({ presenter.model(props) }, block)
        }

        fun FakeServer.sent(method: HttpMethod) = requests.filter { it.method == method }

        test("the versions are filtered") {
            val versions = mutableListOf(
                version(1, PreparedVersionState.READY),
                version(2, PreparedVersionState.READY),
                version(3, PreparedVersionState.FAILED),
            )
            server(versions).open { models ->
                val all = models.awaitModel<OptimizedModel> { it.versions != null }
                all.versions.shouldNotBeNull().map { it.id } shouldBe listOf(1, 2, 3)
                all.space shouldBe "41 GB of 100 GB used"
                all.filters.map { it.label to it.count } shouldBe
                    listOf("All" to 3, "Queued" to 0, "Ready" to 2, "Failed" to 1, "Not needed" to 0)
                all.deleteAll.shouldBeNull()
                // Only those who configure the server get the settings.
                all.spaceLink.shouldBeNull()
                all.hoursLink.shouldBeNull()

                all.onFilterChanged(PreparedVersionState.FAILED)
                val failed = models.awaitModel<OptimizedModel> { it.filter == PreparedVersionState.FAILED && it.versions != null }
                failed.versions
                    .shouldNotBeNull()
                    .single()
                    .problem shouldBe "No space"
                failed.deleteAll.shouldNotBeNull().title shouldBe "Delete all"
            }
        }

        test("only what is lost has to be confirmed") {
            val versions = mutableListOf(version(1, PreparedVersionState.READY), version(2, PreparedVersionState.QUEUED))
            val server = server(versions)
            listOf(1, 2).forEach { id ->
                server.bodies["$VERSIONS/$id"] = {
                    versions.removeAll { it.id == id }
                    ""
                }
            }
            server.open { models ->
                val all = models.awaitModel<OptimizedModel> { it.versions?.size == 2 }
                all.onDelete(all.versions.shouldNotBeNull().first { it.isQueued })
                val ready = models.awaitModel<OptimizedModel> { it.versions?.size == 1 && !it.isBusy }
                server.sent(HttpMethod.Delete).map { it.url.encodedPath } shouldBe listOf("$VERSIONS/2")

                ready.onDelete(ready.versions.shouldNotBeNull().single())
                val asked = models.awaitModel<OptimizedModel> { it.question != null }.question.shouldNotBeNull()
                asked.title shouldBe "Delete Movie 1 in 1080p · 8 Mbps?"
                asked.text shouldBe "Your original files stay."
                server.sent(HttpMethod.Delete).size shouldBe 1
                asked.onConfirm()
                models.awaitModel<OptimizedModel> { it.versions?.isEmpty() == true }.question.shouldBeNull()
            }
            server.sent(HttpMethod.Delete).map { it.url.encodedPath } shouldBe listOf("$VERSIONS/2", "$VERSIONS/1")
        }

        test("everything of a filter is deleted after a question") {
            val server = server(mutableListOf(version(1, PreparedVersionState.QUEUED)))
            server.open { models ->
                models.awaitModel<OptimizedModel> { it.versions != null }.onFilterChanged(PreparedVersionState.QUEUED)
                val queued = models.awaitModel<OptimizedModel> { it.deleteAll != null && it.versions != null }
                queued.deleteAll.shouldNotBeNull().title shouldBe "Cancel all"
                queued.deleteAll.shouldNotBeNull().onRun()
                val asked = models.awaitModel<OptimizedModel> { it.question != null }.question.shouldNotBeNull()
                asked.title shouldBe "Cancel all queued versions?"
                asked.onDismiss()
                models.awaitModel<OptimizedModel> { it.question == null }
            }
            server.sent(HttpMethod.Delete).shouldBeEmpty()
        }

        test("a library is optimized in the usual quality") {
            val server = server(mutableListOf())
            server.open { models ->
                val order = models.awaitModel<OptimizedModel> { it.order != null }.order.shouldNotBeNull()
                order.libraries shouldBe listOf(movies, shows)
                order.libraryId shouldBe movies.id
                order.quality shouldBe usual
                order.onLibraryChanged(shows.id)
                val changed = models.awaitModel<OptimizedModel> { it.order?.libraryId == shows.id }
                changed.order.shouldNotBeNull().onOrder()
                models.awaitModel<OptimizedModel> { it.feedback.message != null }.feedback.message shouldBe
                    "Added 2 versions to the queue."
            }
            val sent = server.sent(HttpMethod.Post).single().body as TextContent
            json.decodeFromString<PrepareVersionsBody>(sent.text) shouldBe PrepareVersionsBody(usual, libraryId = shows.id)
        }

        test("more are shown on request, also more than the server sends at once") {
            val server = server(MutableList(230) { version(it, PreparedVersionState.READY) })
            server.open { models ->
                var shown = models.awaitModel<OptimizedModel> { it.versions != null }
                shown.versions?.size shouldBe 50
                listOf(100, 150, 200, 230).forEach { size ->
                    shown.hasMore shouldBe true
                    shown.onShowMore()
                    shown = models.awaitModel<OptimizedModel> { it.versions?.size == size && !it.isLoading }
                }
                shown.hasMore shouldBe false
                shown.versions
                    .shouldNotBeNull()
                    .map { it.id }
                    .distinct()
                    .size shouldBe 230
            }
            server.requests.mapNotNull { it.url.parameters["limit"]?.toInt() }.max() shouldBe 200
        }

        test("a failure is told and tried again") {
            val server = server(mutableListOf())
            val answer = server.bodies.getValue(VERSIONS)
            server.bodies -= VERSIONS
            server.open { models ->
                val failed = models.awaitModel<OptimizedModel> { it.hasFailed }
                failed.versions.shouldBeNull()
                failed.isLoading shouldBe false
                failed.isForbidden shouldBe false
                server.bodies[VERSIONS] = answer
                failed.onRetry()
                models.awaitModel<OptimizedModel> { it.versions?.isEmpty() == true }.hasFailed shouldBe false
            }
        }
    })
