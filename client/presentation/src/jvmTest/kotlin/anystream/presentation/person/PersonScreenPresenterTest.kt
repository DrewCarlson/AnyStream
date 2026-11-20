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
package anystream.presentation.person

import anystream.client.json
import anystream.models.CreditJob
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.models.api.PersonResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.present
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

private val person = Person(TagId("p"), "Somebody", null)

class PersonScreenPresenterTest :
    FunSpec({
        test("a person is shown with their roles, also after a failure") {
            val server = FakeServer()
            val presenter = PersonScreenPresenter(server.client())
            val props = PersonScreenProps(person.id, server.changes())
            present({ presenter.model(props) }) { models ->
                val failed = models.awaitModel<PersonScreenModel.LoadingFailed>()
                server.bodies["/api/people/p"] = {
                    json.encodeToString(
                        PersonResponse(
                            person = person,
                            tvShows = listOf(show("a"), show("b")),
                            characters = mapOf(MetadataId("a") to listOf("Hero", "")),
                            jobs = mapOf(MetadataId("a") to listOf(CreditJob.DIRECTOR, CreditJob.DIRECTOR)),
                        ),
                    )
                }
                failed.onRetry()
                val loaded = models.awaitModel<PersonScreenModel.Loaded>()
                loaded.movies.shouldBeEmpty()
                loaded.tvShows.map { it.title.name to it.role } shouldContainExactly listOf("a" to "Hero, Director", "b" to "")
            }
        }

        test("a person the server doesn't know is not found") {
            val server = FakeServer()
            server.missing += "/api/people/p"
            val presenter = PersonScreenPresenter(server.client())
            val props = PersonScreenProps(person.id, server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PersonScreenModel.NotFound>()
            }
        }

        test("a server that is too old for the page of a person doesn't know them") {
            val server = FakeServer()
            server.bodies["/api/people/p"] = { "<!doctype html><html></html>" }
            server.contentTypes["/api/people/p"] = "text/html"
            val presenter = PersonScreenPresenter(server.client())
            val props = PersonScreenProps(person.id, server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PersonScreenModel> { it != PersonScreenModel.Loading } shouldBe PersonScreenModel.NotFound
            }
        }
    })
