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
package anystream.presentation.prepared

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PrepareVersionsResponse
import anystream.models.api.PreparedVersionProgress
import anystream.models.api.PreparedVersionView
import anystream.models.api.PreparedVersionsResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.details
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlinx.coroutines.flow.StateFlow

private const val PATH = "/api/prepared-versions"
private val quality = VideoQuality(720, 3_000_000)

private fun version(
    id: Int,
    state: PreparedVersionState,
    sizeBytes: Long? = null,
    problem: String? = null,
) = PreparedVersionView(id, "Pilot", "Show", 1, 2, MetadataId("e"), quality, state, sizeBytes, problem)

private fun response(
    vararg versions: PreparedVersionView,
    current: PreparedVersionProgress? = null,
    waitingFor: String? = null,
) = PreparedVersionsResponse(
    versions = versions.toList(),
    total = versions.size + 1,
    counts = emptyMap(),
    current = current,
    waitingFor = waitingFor,
    usedBytes = 0,
    qualities = listOf(quality),
)

private fun FakeServer.versionsAre(response: PreparedVersionsResponse) {
    bodies[PATH] = { json.encodeToString(response) }
}

private suspend fun StateFlow<Any>.awaitVersions(predicate: (PreparedVersionsModel) -> Boolean): PreparedVersionsModel =
    checkNotNull(awaitModel<MediaScreenModel.Loaded> { it.preparedVersions?.let(predicate) == true }.preparedVersions)

class PreparedVersionsTest :
    FunSpec({
        fun openTitle(
            server: FakeServer,
            permission: Permission = Permission.ManageCollection,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            server.bodies["/api/media/a"] = { details("a") }
            val client = server.client()
            server.session.writePermissions(setOf(permission))
            val presenter = MediaScreenPresenter(client)
            val props = MediaScreenProps(MetadataId("a"), server.changes(client))
            present({ presenter.model(props) }, block)
        }

        suspend fun StateFlow<Any>.openVersions() =
            awaitModel<MediaScreenModel.Loaded> { it.menuOptions.isNotEmpty() }
                .menuOptions
                .first { it.label == "Create optimized versions" }
                .onClick()

        test("only those who manage the library prepare versions") {
            openTitle(FakeServer(), Permission.ViewCollection) { models ->
                models.awaitModel<MediaScreenModel.Loaded>().menuOptions.shouldBeEmpty()
            }
        }

        test("the progress is shown while it is open") {
            val server = FakeServer()
            val queued = version(1, PreparedVersionState.QUEUED)
            server.versionsAre(response(queued, version(2, PreparedVersionState.QUEUED), current = PreparedVersionProgress(1, 0.426f)))
            openTitle(server) { models ->
                models.openVersions()
                val opened = models.awaitVersions { it.versions != null }
                opened.versions?.map { it.state } shouldBe listOf("Transcoding, 42%", "Queued")
                opened.versions?.first()?.run { name to quality } shouldBe ("Show · S1 E2 · Pilot" to "720p · 3 Mbps")
                opened.moreCount shouldBe 1
                opened.qualities shouldBe listOf(quality)

                server.versionsAre(response(queued, current = PreparedVersionProgress(1, 0.5f), waitingFor = "Waits"))
                models.awaitVersions { it.versions?.first()?.state == "Paused at 50%" }.waitingFor shouldBe "Waits"

                server.versionsAre(
                    response(
                        version(1, PreparedVersionState.READY, sizeBytes = 2_000_000_000),
                        version(2, PreparedVersionState.FAILED, problem = "Broken"),
                    ),
                )
                val done = models.awaitVersions { it.versions?.first()?.isQueued == false }.versions.orEmpty()
                done.map { it.state } shouldBe listOf("Ready · 2 GB", "Failed")
                done.map { it.canRetry } shouldBe listOf(false, true)
                done.last().problem shouldBe "Broken"

                // What was loaded stays without a connection.
                server.bodies.remove(PATH)
                opened.onDismiss()
                models.awaitModel<MediaScreenModel.Loaded> { it.preparedVersions == null }
            }
        }

        test("the seasons to choose from have their number and name") {
            val named = season(2, "Blood War")
            TvShowResponse(show("show"), listOf(season(1), named)).preparedTargets().map { it.name } shouldBe
                listOf("All seasons", "Season 1", "Season 2 · Blood War")
            SeasonResponse(show("show"), named).preparedTargets() shouldBe listOf(PreparedTarget(named.id, "Season 2 · Blood War"))
        }

        test("versions are ordered and deleted") {
            val server = FakeServer()
            server.versionsAre(response())
            openTitle(server) { models ->
                models.openVersions()
                val opened = models.awaitVersions { it.versions != null }
                opened.targets shouldBe listOf(PreparedTarget(MetadataId("a"), "All seasons"))
                server.bodies[PATH] = { json.encodeToString(PrepareVersionsResponse(added = 2)) }
                opened.onOrder(quality)
                models.awaitVersions { it.message == "Added 2 versions to the queue." }

                server.versionsAre(response(version(7, PreparedVersionState.READY)))
                val ready = models.awaitVersions { it.versions?.size == 1 }
                ready.onDelete(ready.versions.orEmpty().single())
                models.awaitVersions { it.message == "Couldn't delete the version." }
                server.bodies["$PATH/7"] = { "" }
                server.versionsAre(response())
                ready.onDelete(ready.versions.orEmpty().single())
                models.awaitVersions { it.versions?.isEmpty() == true }.message shouldBe null
            }
            server.requests.filter { it.method != HttpMethod.Get }.map { "${it.method.value} ${it.url.encodedPath}" } shouldBe
                listOf("POST $PATH", "DELETE $PATH/7", "DELETE $PATH/7")
        }

        test("older servers can't prepare versions") {
            val server = FakeServer()
            server.bodies[PATH] = { "<!doctype html><html></html>" }
            server.contentTypes[PATH] = "text/html"
            openTitle(server) { models ->
                models.openVersions()
                models.awaitVersions { it.failure != null }.failure shouldBe "Update your server to create optimized versions."
            }
        }
    })
