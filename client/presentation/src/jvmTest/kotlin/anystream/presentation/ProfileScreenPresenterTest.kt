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

import anystream.client.SignOut
import anystream.client.json
import anystream.models.Permission
import anystream.models.api.ProblemReportsCount
import anystream.presentation.profile.ProfileScreenModel
import anystream.presentation.profile.ProfileScreenPresenter
import anystream.presentation.profile.ProfileScreenProps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class ProfileScreenPresenterTest :
    FunSpec({
        fun props(onServerClicked: (() -> Unit)?) = ProfileScreenProps({}, {}, {}, {}, {}, {}, {}, {}, onServerClicked)

        fun FakeServer.presenter(permission: Permission): ProfileScreenPresenter {
            bodies["/api/problems/count"] = { json.encodeToString(ProblemReportsCount(2)) }
            val client = client()
            session.writePermissions(setOf(permission))
            return ProfileScreenPresenter(client, SignOut(client))
        }

        test("administrators get to the server and see how many problems are open") {
            var opened = 0
            val presenter = FakeServer().presenter(Permission.Global)
            present({ presenter.model(props { opened++ }) }) { models ->
                models.awaitModel<ProfileScreenModel> { it.openProblemCount == 2 }.onServerClicked.shouldNotBeNull()()
                opened shouldBe 1
            }
        }

        test("nobody else is asked about problems") {
            val server = FakeServer()
            val presenter = server.presenter(Permission.ViewCollection)
            present({ presenter.model(props(null)) }) { models ->
                val model = models.awaitModel<ProfileScreenModel>()
                model.onServerClicked.shouldBeNull()
                model.openProblemCount shouldBe 0
            }
            server.requests.none { it.url.encodedPath == "/api/problems/count" } shouldBe true
        }
    })
