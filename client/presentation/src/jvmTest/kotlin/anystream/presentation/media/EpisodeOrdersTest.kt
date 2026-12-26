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
package anystream.presentation.media

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.ChooseEpisodeOrderBody
import anystream.models.api.DEFAULT_EPISODE_ORDER
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrderOption
import anystream.models.api.EpisodeOrderSource
import anystream.models.api.EpisodeOrdersResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.details
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private const val PATH = "/api/media/a/episode-order"
private const val LABEL = "Change episode order"
private val default = EpisodeOrderOption(DEFAULT_EPISODE_ORDER, "Default", EpisodeOrderKind.DEFAULT, "tmdb", 1, 20)
private val dvd = EpisodeOrderOption("tvdb-dvd", "DVD", EpisodeOrderKind.DVD, "tvdb", 2, 19)
private val source = EpisodeOrderSource("tvdb", "Thanks", "https://thetvdb.com")
private val automatic = EpisodeOrdersResponse(listOf(default, dvd), sources = listOf(source))
private val chosen = automatic.copy(current = dvd.id, isChosen = true)

private fun FakeServer.ordersAre(response: EpisodeOrdersResponse) {
    bodies[PATH] = { json.encodeToString(response) }
}

private val MediaScreenModel.Loaded.changeOrder get() = menuOptions.find { it.label == LABEL }

private suspend fun StateFlow<Any>.openOrders(): EpisodeOrdersModel {
    awaitModel<MediaScreenModel.Loaded> { it.changeOrder != null }.changeOrder?.onClick?.invoke()
    return awaitOrders { true }
}

private suspend fun StateFlow<Any>.awaitOrders(predicate: (EpisodeOrdersModel) -> Boolean): EpisodeOrdersModel =
    awaitModel<MediaScreenModel.Loaded> { it.episodeOrders?.let(predicate) == true }.episodeOrders.shouldNotBeNull()

class EpisodeOrdersTest :
    FunSpec({
        fun openShow(
            server: FakeServer,
            permission: Permission = Permission.ManageCollection,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            server.bodies.putIfAbsent("/api/media/a") { details("a") }
            val client = server.client()
            server.session.writePermissions(setOf(permission))
            val presenter = MediaScreenPresenter(client)
            val props = MediaScreenProps(MetadataId("a"), server.changes(client))
            present({ presenter.model(props) }, block)
        }

        test("only shows with several orders offer them, and only to those who manage the library") {
            val server = FakeServer()
            server.ordersAre(automatic)
            openShow(server, Permission.ViewCollection) { models ->
                delay(1.seconds)
                models.awaitModel<MediaScreenModel.Loaded>().changeOrder.shouldBeNull()
            }
            server.requests.none { it.url.encodedPath == PATH } shouldBe true

            listOf(EpisodeOrdersResponse(emptyList()), EpisodeOrdersResponse(listOf(default))).forEach { response ->
                server.ordersAre(response)
                openShow(server) { models ->
                    delay(1.seconds)
                    models.awaitModel<MediaScreenModel.Loaded>().run {
                        menuOptions.isNotEmpty() shouldBe true
                        changeOrder.shouldBeNull()
                    }
                }
            }
        }

        test("orders are offered as soon as the provider is ready") {
            val server = FakeServer()
            server.ordersAre(automatic)
            server.statuses[PATH] = HttpStatusCode.ServiceUnavailable
            openShow(server) { models ->
                delay(1.seconds)
                models.awaitModel<MediaScreenModel.Loaded>().changeOrder.shouldBeNull()
                server.statuses.remove(PATH)
                models.awaitModel<MediaScreenModel.Loaded> { it.changeOrder != null }
            }
        }

        test("a show is moved to another order and back, and its seasons are loaded again") {
            val server = FakeServer()
            server.ordersAre(automatic)
            openShow(server) { models ->
                val opened = models.openOrders()
                opened.choices.map { Triple(it.name, it.detail, it.isSelected) } shouldBe listOf(
                    Triple("Automatic", "Based on your file names: Default", true),
                    Triple("Default", "1 season, 20 episodes", false),
                    Triple("DVD", "2 seasons, 19 episodes · TheTVDB", false),
                )
                opened.sources shouldBe listOf(source)
                opened.onMatchFiles.shouldBeNull()
                opened.onChoose(opened.choices.first())
                models.awaitOrders { true }.isUpdating shouldBe false

                server.ordersAre(chosen.copy(isUpdating = true))
                opened.onChoose(opened.choices.last())
                val updating = models.awaitOrders { it.isUpdating && it.choices.last().isSelected }
                // Nothing else can be chosen meanwhile.
                updating.onChoose(updating.choices.first())
                val show = TvShowResponse(show("a"), listOf(season(1), season(2)))
                server.bodies["/api/media/a"] = { json.encodeToString<MediaLookupResponse>(show) }
                server.ordersAre(chosen)
                models.awaitModel<MediaScreenModel.Loaded> { it.seasons.size == 2 }
                val done = models.awaitOrders { !it.isUpdating }
                done.message.shouldBeNull()
                done.choices.first().detail shouldBe "Based on your file names"

                server.ordersAre(chosen.copy(fileOrder = dvd.id, isUpdating = true))
                done.onMatchFiles.shouldNotBeNull()()
                models.awaitOrders { it.isUpdating && it.isMatched }.message.shouldBeNull()
                server.ordersAre(chosen.copy(fileOrder = dvd.id))
                val matched = models.awaitOrders { it.message == "The files were matched again." }
                // It is still there, but does nothing.
                matched.onMatchFiles.shouldNotBeNull()()
                matched.onChoose(matched.choices.first())
                models.awaitOrders { !it.isUpdating && it.message == null }.onMatchFiles.shouldBeNull()
            }
            val sent = server.requests.filter { it.method != HttpMethod.Get }
            sent.map { it.method to it.url.encodedPath } shouldBe
                listOf(HttpMethod.Put to PATH, HttpMethod.Put to PATH, HttpMethod.Delete to PATH)
            sent.take(2).map { json.decodeFromString<ChooseEpisodeOrderBody>(it.body.toByteArray().decodeToString()) } shouldBe
                listOf(ChooseEpisodeOrderBody(dvd.id), ChooseEpisodeOrderBody(dvd.id, matchFiles = true))
        }

        test("a failure is told, also when it was closed") {
            val server = FakeServer()
            server.ordersAre(automatic)
            openShow(server) { models ->
                val opened = models.openOrders()
                server.statuses[PATH] = HttpStatusCode.BadGateway
                opened.onChoose(opened.choices.last())
                val failed = models.awaitOrders { it.message != null }
                failed.message shouldBe "Couldn't change the episode order. Check your connection and try again."
                failed.isUpdating shouldBe false
                failed.choices.first().isSelected shouldBe true

                val answer = CompletableDeferred<String>()
                server.bodies[PATH] = { answer.await() }
                failed.onChoose(failed.choices.last())
                failed.onDismiss()
                models.awaitModel<MediaScreenModel.Loaded> { it.episodeOrders == null }
                answer.complete("")
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null }.feedback?.title shouldBe failed.message
            }
        }

        test("an update that takes too long doesn't block other changes") {
            val server = FakeServer()
            server.ordersAre(chosen.copy(isUpdating = true))
            openShow(server) { models ->
                models.openOrders()
                models.awaitOrders { it.isUpdating }
                delay(200.seconds)
                models.awaitOrders { !it.isUpdating }.message shouldBe
                    "This is taking longer than usual. Open the show again later to see the new order."

                // Also when it was closed meanwhile.
                val opened = models.awaitOrders { true }
                opened.onChoose(opened.choices.first())
                opened.onDismiss()
                delay(200.seconds)
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null }.feedback?.title shouldBe
                    "This is taking longer than usual. Open the show again later to see the new order."
            }
        }

        test("nobody asks for the orders forever") {
            val server = FakeServer()
            server.ordersAre(automatic)
            server.statuses[PATH] = HttpStatusCode.ServiceUnavailable
            openShow(server) { delay(1.hours) }
            server.requests.count { it.url.encodedPath == PATH } shouldBe 10
        }
    })
