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

import anystream.client.DiscoveredServer
import anystream.client.ServerDiscovery
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiProps
import anystream.presentation.app.AuthState
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration.Companion.seconds

private const val PUBLIC = "https://media.example.com"
private const val LOCAL = "http://10.0.0.5:8888"

class NearbyServersTest :
    FunSpec({
        val home = DiscoveredServer("Home", listOf(PUBLIC, LOCAL))
        var searches = 0
        val discovery = ServerDiscovery {
            flow {
                searches++
                emit(listOf(home))
            }
        }

        beforeTest { searches = 0 }

        /** @param onPublic what happens instead of an answer of the public address. */
        fun fakeServer(onPublic: suspend () -> Unit = {}) =
            FakeServer(signedIn = false).apply {
                bodies["/api/users/auth-types"] = {
                    if (requests.last().url.host == "media.example.com") onPublic()
                    "[]"
                }
            }

        suspend fun StateFlow<Any>.awaitLogin(predicate: (LoginScreenModel) -> Boolean = { true }): LoginScreenModel =
            awaitModel<AppUiModel> { model -> (model.screen as? LoginScreenModel)?.let(predicate) == true }.screen as LoginScreenModel

        test("choosing a server connects to its first address, and only a visible screen searches") {
            val server = fakeServer()
            val client = server.client()
            val presenter = appUiPresenter(server, client, serverDiscovery = discovery)
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed, serverUrl = "https://test.local")) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.Login)
                val login = models.awaitLogin { it.isServerUrlValid }
                login.nearbyServers.replacements shouldBe 0
                searches shouldBe 0
                login.nearbyServers.servers.first() shouldBe listOf(home)

                login.nearbyServers.onSelect(home)
                val chosen = models.awaitLogin { it.isServerUrlValid && it.serverUrl == PUBLIC }
                chosen.nearbyServers.replacements shouldBe 1
                client.core.serverUrl shouldBe PUBLIC
                // Nothing is signed in or sent without the user.
                val paths = server.requests.filter { it.url.host == "media.example.com" }.map { it.url.encodedPath }
                (paths.toSet() - setOf("/api/users/auth-types", "/api/ws/users/pair")) shouldBe emptySet()
            }
        }

        listOf(
            Pair<String, suspend () -> Unit>("refuses") { error("Unreachable") },
            Pair<String, suspend () -> Unit>("doesn't answer") { awaitCancellation() },
        ).forEach { (problem, onPublic) ->
            test("the next address is tried when the first one $problem") {
                val server = fakeServer(onPublic)
                val client = server.client()
                val presenter = appUiPresenter(server, client, serverDiscovery = discovery)
                present({ presenter.model(AppUiProps(authState = AuthState.Unauthed, serverUrl = "https://test.local")) }) { models ->
                    models.awaitModel<AppUiModel>().navigate(Routes.Login)
                    models.awaitLogin { it.isServerUrlValid }.nearbyServers.onSelect(home)
                    models.awaitLogin { it.isServerUrlValid && it.serverUrl == LOCAL }.nearbyServers.replacements shouldBe 2
                    client.core.serverUrl shouldBe LOCAL
                }
            }
        }

        test("typing another address ends the attempts") {
            val server = fakeServer { awaitCancellation() }
            val presenter = appUiPresenter(server, serverDiscovery = discovery)
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed, serverUrl = "https://test.local")) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.Login)
                models.awaitLogin { it.isServerUrlValid }.nearbyServers.onSelect(home)
                models.awaitLogin { it.serverUrl == PUBLIC }.onServerUrlChanged("https://typed.example")
                models.awaitLogin { it.isServerUrlValid && it.serverUrl == "https://typed.example" }
                delay(10.seconds)
                models.awaitLogin().serverUrl shouldBe "https://typed.example"
                server.requests.map { it.url.host } shouldNotContain "10.0.0.5"
            }
        }

        test("a server can also be chosen to create an account") {
            val server = fakeServer()
            val presenter = appUiPresenter(server, serverDiscovery = discovery)
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed, serverUrl = "https://test.local")) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.SignUp)
                val signup = models.awaitModel<AppUiModel> { it.screen is SignupScreenModel }.screen as SignupScreenModel
                signup.nearbyServers.onSelect(home)
                models.awaitModel<AppUiModel> { model ->
                    (model.screen as? SignupScreenModel)?.run { isServerUrlValid && serverUrl == PUBLIC } == true
                }
            }
        }
    })
