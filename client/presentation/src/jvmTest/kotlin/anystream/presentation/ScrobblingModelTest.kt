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
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleLoginResult
import anystream.models.api.ScrobbleLoginState
import anystream.models.api.ScrobbleService.LISTENBRAINZ
import anystream.models.api.ScrobbleService.TRAKT
import anystream.presentation.account.ScrobblingModel
import anystream.presentation.account.details
import anystream.presentation.account.scrobblingModel
import anystream.presentation.account.warning
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode

private const val PATH = "/api/scrobbling"

class ScrobblingModelTest :
    FunSpec({
        val none = listOf(ScrobbleConnection(TRAKT), ScrobbleConnection(LISTENBRAINZ))

        test("an account is connected on the page of the service") {
            val server = FakeServer()
            val login = ScrobbleLogin("1", "https://trakt.tv/activate", "ABCD", intervalSeconds = 1)
            server.bodies[PATH] = { json.encodeToString(none) }
            server.bodies["$PATH/TRAKT/login"] = { json.encodeToString(login) }
            server.bodies["$PATH/TRAKT/login/1"] = { json.encodeToString(ScrobbleLoginResult(ScrobbleLoginState.WAITING)) }
            val client = server.client()
            present({ scrobblingModel(client.scrobbling, 0) }) { models ->
                models.awaitModel<ScrobblingModel> { it.connections == none }.onConnect(TRAKT)
                models.awaitModel<ScrobblingModel> { it.login == login }.connecting shouldBe TRAKT

                val connected = listOf(ScrobbleConnection(TRAKT, "lea"), ScrobbleConnection(LISTENBRAINZ))
                server.bodies[PATH] = { json.encodeToString(connected) }
                server.bodies["$PATH/TRAKT/login/1"] = { json.encodeToString(ScrobbleLoginResult(ScrobbleLoginState.CONNECTED)) }
                models.awaitModel<ScrobblingModel> { it.connections == connected && it.connecting == null }.login.shouldBeNull()
            }
        }

        listOf(
            HttpStatusCode.BadRequest to "ListenBrainz doesn't know this token.",
            HttpStatusCode.Forbidden to "Sign in with your password to connect an account.",
        ).forEach { (status, reason) ->
            test("the server tells why it can't connect with status ${status.value}") {
                val server = FakeServer()
                server.bodies[PATH] = { json.encodeToString(none) }
                server.bodies["$PATH/LISTENBRAINZ"] = { reason }
                server.statuses["$PATH/LISTENBRAINZ"] = status
                val client = server.client()
                present({ scrobblingModel(client.scrobbling, 0) }) { models ->
                    models.awaitModel<ScrobblingModel> { it.connections == none }.onConnect(LISTENBRAINZ)
                    models.awaitModel<ScrobblingModel> { it.connecting == LISTENBRAINZ }.onEnterToken("wrong")
                    val failed = models.awaitModel<ScrobblingModel> { it.error != null && !it.isBusy }
                    failed.error shouldBe reason
                    failed.connecting shouldBe LISTENBRAINZ
                    failed.onCancel()
                    models.awaitModel<ScrobblingModel> { it.connecting == null }.error.shouldBeNull()
                }
            }
        }

        test("a connection tells what it is for and what is wrong with it") {
            ScrobbleConnection(TRAKT).details shouldBe "Movies and episodes"
            ScrobbleConnection(TRAKT, "lea", waiting = 2).details shouldBe "Connected as lea · 2 waiting to sync"
            ScrobbleConnection(TRAKT, "lea").warning.shouldBeNull()
            ScrobbleConnection(TRAKT, "lea", problem = "Down.").warning shouldBe "Down. The server will try again later."
            ScrobbleConnection(TRAKT, "lea", problem = "Ended.", isRejected = true).warning shouldBe
                "Ended. Reconnect to continue. Nothing will be lost."
        }
    })
