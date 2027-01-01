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
package anystream.presentation

import anystream.client.json
import anystream.models.api.HomeLayout
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.presentation.home.move
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.settings.HomeSettingsScreenPresenter
import anystream.presentation.settings.HomeSettingsScreenProps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred

private const val PATH = "/api/home/layout"
private val usualRows = HomeRowType.entries.map { HomeRow(it.id, it.title) }

private fun FakeServer.answerLayout(rows: List<HomeRow>) {
    bodies[PATH] = { json.encodeToString(HomeLayout(rows)) }
}

private val FakeServer.savedLayouts: List<List<HomeRow>>
    get() = requests
        .filter { it.method == HttpMethod.Put }
        .map { json.decodeFromString<HomeLayout>((it.body as TextContent).text).rows }

class HomeSettingsScreenPresenterTest :
    FunSpec({
        test("the rows load after a retry") {
            val server = FakeServer()
            val presenter = HomeSettingsScreenPresenter(server.client())
            present({ presenter.model(HomeSettingsScreenProps) }) { models ->
                val failed = models.awaitModel<HomeSettingsScreenModel.LoadingFailed>()
                server.answerLayout(usualRows)
                failed.onRetry.shouldNotBeNull().invoke()
                models.awaitModel<HomeSettingsScreenModel.Loaded>().rows shouldBe usualRows
            }
        }

        test("an older server is named as the reason, without another try") {
            val server = FakeServer().apply {
                bodies[PATH] = { "<html></html>" }
                contentTypes[PATH] = "text/html"
            }
            val presenter = HomeSettingsScreenPresenter(server.client())
            present({ presenter.model(HomeSettingsScreenProps) }) { models ->
                val failed = models.awaitModel<HomeSettingsScreenModel.LoadingFailed>()
                failed.message shouldBe "Update your server to customize your home screen."
                failed.onRetry.shouldBeNull()
            }
        }

        test("changes are shown at once and saved one after the other, and one that fails is undone") {
            val server = FakeServer().apply { answerLayout(usualRows) }
            val presenter = HomeSettingsScreenPresenter(server.client())
            val first = usualRows.move(0, 1)
            val second = first.move(1, 1)
            val last = second.move(2, 1)
            present({ presenter.model(HomeSettingsScreenProps) }) { models ->
                val loaded = models.awaitModel<HomeSettingsScreenModel.Loaded>()
                val firstAnswer = CompletableDeferred<String>()
                val isLastAsked = CompletableDeferred<Unit>()
                var saves = 0
                server.bodies[PATH] = {
                    when (++saves) {
                        1 -> firstAnswer.await()
                        2 -> "".also { isLastAsked.complete(Unit) }
                        else -> error("offline")
                    }
                }
                listOf(first, second, last).forEach { rows ->
                    loaded.onRowsChange(rows)
                    models.awaitModel<HomeSettingsScreenModel.Loaded> { it.rows == rows }
                }
                firstAnswer.complete("")
                isLastAsked.await()

                loaded.onRowsChange(usualRows)
                val failed = models.awaitModel<HomeSettingsScreenModel.Loaded> { it.message != null }
                failed.rows shouldBe last
                failed.onMessageShown()
                models.awaitModel<HomeSettingsScreenModel.Loaded> { it.message == null }
            }
            server.savedLayouts shouldBe listOf(first, last, usualRows)
        }

        test("rows that the user added are removed when they are missing") {
            val server = FakeServer().apply {
                answerLayout(listOf(HomeRow("collection:a", "Kids")) + usualRows)
                bodies["/api/home/rows/collection:a"] = { "" }
            }
            val presenter = HomeSettingsScreenPresenter(server.client())
            val isSaved = CompletableDeferred<Unit>()
            present({ presenter.model(HomeSettingsScreenProps) }) { models ->
                val loaded = models.awaitModel<HomeSettingsScreenModel.Loaded>()
                server.bodies[PATH] = { "".also { isSaved.complete(Unit) } }
                loaded.onRowsChange(usualRows)
                models.awaitModel<HomeSettingsScreenModel.Loaded> { it.rows == usualRows }
                isSaved.await()
            }
            server.requests.filter { it.method != HttpMethod.Get }.map { "${it.method.value} ${it.url.encodedPath}" } shouldBe
                listOf("DELETE /api/home/rows/collection:a", "PUT $PATH")
        }

        test("a reset shows all rows in their usual order") {
            val unknown = HomeRow("from the future", "New")
            val server = FakeServer().apply {
                answerLayout(listOf(unknown) + usualRows.reversed().map { it.copy(isHidden = true) })
            }
            val presenter = HomeSettingsScreenPresenter(server.client())
            present({ presenter.model(HomeSettingsScreenProps) }) { models ->
                val loaded = models.awaitModel<HomeSettingsScreenModel.Loaded>()
                loaded.onReset.shouldNotBeNull().invoke()
                val reset = models.awaitModel<HomeSettingsScreenModel.Loaded> { it.onReset == null }
                reset.rows shouldBe usualRows + unknown
            }
        }

        test("a row that the server has removed doesn't come back when the rest can't be saved") {
            val pin = HomeRow("collection:a", "Kids")
            val server = FakeServer().apply { answerLayout(usualRows + pin) }
            val presenter = HomeSettingsScreenPresenter(server.client())
            present({ presenter.model(HomeSettingsScreenProps) }) { models ->
                val loaded = models.awaitModel<HomeSettingsScreenModel.Loaded>()
                server.bodies[PATH] = { error("offline") }
                loaded.onRowsChange(usualRows.move(0, 1))
                val kept = models.awaitModel<HomeSettingsScreenModel.Loaded> { it.message != null }
                kept.rows shouldBe usualRows + pin
                kept.onMessageShown()
                models.awaitModel<HomeSettingsScreenModel.Loaded> { it.message == null }

                server.bodies["/api/home/rows/collection:a"] = { "" }
                loaded.onRowsChange(usualRows.move(0, 1))
                models.awaitModel<HomeSettingsScreenModel.Loaded> { it.message != null }.rows shouldBe usualRows
            }
        }
    })
