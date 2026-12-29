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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionResponse
import anystream.models.api.DeviceEvent
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.PairingDevice
import anystream.models.api.PairingLink
import anystream.models.api.PlayerCommand
import anystream.models.api.WatchGroupId
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiProps
import anystream.presentation.app.AuthState
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.routing.AppShortcut
import anystream.routing.DeepLinks
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.websocket.Frame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

private const val SERVER = "https://test.local"
private const val PAIRING = "/api/users/session/pairing"
private const val CODE = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"

private val AppUiModel.pairing get() = (screen as? PairingScannerScreenModel)?.state

class LinksTest :
    FunSpec({
        val episode = episode(1, 1)
        val file = link(episode).id

        fun FakeServer.answerEpisode(hasFile: Boolean = true) {
            bodies["/api/media/${episode.id}"] = {
                json.encodeToString<MediaLookupResponse>(
                    EpisodeResponse(episode = episode, show = show("show"), mediaLinks = listOf(link(episode)).filter { hasFile }),
                )
            }
        }

        fun FakeServer.hosts() = requests.map { it.url.host }.toSet()

        test("a link opens the details on top of the open screens, whether the app runs or is started by it") {
            val server = FakeServer().apply { answerEpisode() }
            val links = DeepLinks()
            links.open("anystream://open/media/first?server=$SERVER")
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                models.awaitModel<AppUiModel> { it.screenKeys == listOf("home/home", "home/media/first") }
                links.pending.value.shouldBeNull()
                links.open("anystream://open/media/${episode.id}")
                val details = models.awaitModel<AppUiModel> { (it.screen as? MediaScreenModel.Loaded)?.play != null }
                details.screenKeys shouldContainExactly listOf("home/home", "home/media/first", "home/media/${episode.id}")
                (details.screen as MediaScreenModel.Loaded).shareUrl shouldBe "$SERVER/media/${episode.id}"
            }
        }

        test("a link from another app never plays, and ends what is playing instead of covering it") {
            val server = FakeServer().apply { answerEpisode() }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.Player(MediaLinkId("other")))
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }
                links.open("anystream://open/play/${episode.id}")
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }
                delay(200.milliseconds)
                (models.value as AppUiModel).screenKeys shouldContainExactly listOf("home/home", "home/media/${episode.id}")
            }
        }

        test("the link of a group shows the title and asks whether to join") {
            val server = FakeServer().apply { answerEpisode() }
            val client = server.client()
            val links = DeepLinks()
            val presenter = appUiPresenter(server, client, links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                links.open("anystream://open/media/${episode.id}?group=0a1b2c3d4e")
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }.screenKeys shouldContainExactly
                    listOf("home/home", "home/media/${episode.id}")
                client.together.invitation.value
                    ?.groupId shouldBe WatchGroupId("0a1b2c3d4e")
                client.together.group.value
                    .shouldBeNull()
            }
        }

        test("a shortcut leads to its page once the user is signed in, and ends what is playing") {
            val links = DeepLinks().apply { open(AppShortcut.SEARCH) }
            val presenter = appUiPresenter(FakeServer(), deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                val search = models.awaitModel<AppUiModel> { it.screenKeys == listOf("search/search") }
                search.selectedTab shouldBe Routes.Search
                search.navigate(Routes.Player(MediaLinkId("other")))
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }
                links.open(AppShortcut.DOWNLOADS)
                models.awaitModel<AppUiModel> { it.screenKeys == listOf("libraries/libraries", "libraries/saved") }
                links.open(AppShortcut.REQUESTS)
                models.awaitModel<AppUiModel> { it.screenKeys == listOf("libraries/libraries", "libraries/requests") }
            }
        }

        test("another device opens a player, and replaces what is playing") {
            val socket = FakeSocket()
            val server = FakeServer().apply { sockets["/api/ws/devices"] = { socket } }
            val client = server.client()
            val presenter = appUiPresenter(server, client)
            val connection = CoroutineScope(Dispatchers.Unconfined).launch { client.together.stayConnected() }

            suspend fun open(id: String) {
                val command = PlayerCommand.Open(MediaLinkId(id))
                socket.incoming.send(Frame.Text(json.encodeToString<DeviceEvent>(DeviceEvent.Command(command))))
            }
            try {
                present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                    models.awaitModel<AppUiModel> { it.screenKeys == listOf("home/home") }
                    open("first")
                    models.awaitModel<AppUiModel> { it.screenKeys == listOf("home/home", "home/player/first") }
                    client.together.openRequest.value
                        .shouldBeNull()
                    open("second")
                    models.awaitModel<AppUiModel> { it.screenKeys == listOf("home/home", "home/player/second") }
                }
            } finally {
                connection.cancel()
            }
        }

        test("the launcher continues with the file that the server has now") {
            val server = FakeServer().apply { answerEpisode() }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                models.awaitModel<AppUiModel>()
                links.open("anystream://open/play/${episode.id}?server=$SERVER", canPlay = true)
                val player = models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }
                player.screenKeys shouldContainExactly listOf("home/home", "home/media/${episode.id}", "home/player/$file")
                player.goBack()
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel }
                delay(200.milliseconds)
                (models.value as AppUiModel).screenKeys.last() shouldBe "home/media/${episode.id}"
            }
        }

        test("the launcher starts a player again that was left open") {
            val server = FakeServer().apply { answerEpisode() }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.navigate(Routes.Details(episode.id))
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }
                home.navigate(Routes.Player(file))
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }

                val response = server.bodies.getValue("/api/media/${episode.id}")
                val answer = CompletableDeferred<Unit>()
                server.bodies["/api/media/${episode.id}"] = {
                    answer.await()
                    response()
                }
                links.open("anystream://open/play/${episode.id}", canPlay = true)
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loading }
                answer.complete(Unit)
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }.screenKeys shouldContainExactly
                    listOf("home/home", "home/media/${episode.id}", "home/player/$file")
            }
        }

        test("what the launcher starts doesn't go on with the playlist that was open") {
            val server = FakeServer().apply { answerEpisode() }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.navigate(Routes.Playlist(UserListId("list")))
                // The playlist can contain the same title.
                home.navigate(Routes.Player(file, UserListId("list")))
                models.awaitModel<AppUiModel> { (it.screen as? VideoPlayerModel)?.playlistId != null }

                links.open("anystream://open/play/${episode.id}", canPlay = true)
                val player = models.awaitModel<AppUiModel> { it.screen.run { this is VideoPlayerModel && playlistId == null } }
                player.screenKeys shouldContainExactly
                    listOf("home/home", "home/playlists/list", "home/media/${episode.id}", "home/player/$file")
                (player.screen as VideoPlayerModel).onPlayEpisode(MediaLinkId("next"))
                val next = models.awaitModel<AppUiModel> { (it.screen as? VideoPlayerModel)?.mediaLinkId == MediaLinkId("next") }
                (next.screen as VideoPlayerModel).playlistId.shouldBeNull()
            }
        }

        test("the launcher leads to the details when the file is gone or the user leaves before it is known") {
            val server = FakeServer().apply { answerEpisode(hasFile = false) }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                models.awaitModel<AppUiModel>()
                links.open("anystream://open/play/${episode.id}", canPlay = true)
                val details = models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }
                (details.screen as MediaScreenModel.Loaded).play.shouldBeNull()
                details.goBack()
                models.awaitModel<AppUiModel> { it.screen is HomeScreenModel }

                server.answerEpisode()
                val response = server.bodies.getValue("/api/media/${episode.id}")
                val answer = CompletableDeferred<Unit>()
                server.bodies["/api/media/${episode.id}"] = {
                    answer.await()
                    response()
                }
                links.open("anystream://open/play/${episode.id}", canPlay = true)
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loading }.goBack()
                models.awaitModel<AppUiModel> { it.screen is HomeScreenModel }.navigate(Routes.Details(episode.id))
                answer.complete(Unit)
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }
                delay(200.milliseconds)
                (models.value as AppUiModel).screenKeys.last() shouldBe "home/media/${episode.id}"
            }
        }

        test("a link waits until the user has signed in and the login has left its screen") {
            val server = FakeServer(signedIn = false).apply { answerEpisode() }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            var authState by mutableStateOf<AuthState>(AuthState.Unauthed)
            present({ presenter.model(AppUiProps(authState = authState, serverUrl = SERVER)) }) { models ->
                links.open("anystream://open/media/${episode.id}")
                val welcome = models.awaitModel<AppUiModel>()
                welcome.linkPrompt.shouldBeNull()
                welcome.navigate(Routes.Login)
                models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }
                // The login leaves by itself when there is a session at its start.
                delay(200.milliseconds)
                server.session.writeToken("new-token")
                authState = authed
                delay(200.milliseconds)
                (models.value as AppUiModel).screenKeys shouldContainExactly listOf("welcome/welcome", "welcome/login")
                // What the login does at its end.
                welcome.onSelectTab(Routes.Home)
                models.awaitModel<AppUiModel> { it.screenKeys == listOf("home/home", "home/media/${episode.id}") }
                links.pending.value.shouldBeNull()
            }
        }

        test("a link to another server only asks") {
            val server = FakeServer().apply { answerEpisode() }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                val url = "anystream://open/play/${episode.id}?server=https://other.example"
                links.open(url, canPlay = true)
                val prompt = models.awaitModel<AppUiModel> { it.linkPrompt != null }
                prompt.linkPrompt.shouldNotBeNull().run {
                    this.server shouldBe "https://other.example"
                    currentServer shouldBe SERVER
                }
                delay(200.milliseconds)
                (models.value as AppUiModel).screenKeys shouldContainExactly listOf("home/home")
                server.hosts() shouldBe setOf("test.local")
                server.session.fetchToken() shouldBe "test-token"
                prompt.linkPrompt.onDismiss()
                models.awaitModel<AppUiModel> { it.linkPrompt == null }.screenKeys shouldContainExactly listOf("home/home")

                links.open(url)
                models
                    .awaitModel<AppUiModel> { it.linkPrompt != null }
                    .linkPrompt
                    .shouldNotBeNull()
                    .onOpenHere
                    .shouldNotBeNull()()
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }.linkPrompt.shouldBeNull()
                server.hosts() shouldBe setOf("test.local")
            }
        }

        test("the user can sign out and sign in to the other server, which never gets the session") {
            val server = FakeServer().apply {
                answerEpisode()
                bodies["/api/users/auth-types"] = { "[]" }
            }
            val client = server.client()
            val links = DeepLinks()
            val presenter = appUiPresenter(server, client, links)
            var authState by mutableStateOf<AuthState>(authed)
            var serverUrl by mutableStateOf(SERVER)
            present({ presenter.model(AppUiProps(authState = authState, serverUrl = serverUrl)) }) { models ->
                links.open("anystream://open/media/${episode.id}?server=https://other.example")
                val prompt = models.awaitModel<AppUiModel> { it.linkPrompt != null }
                prompt.linkPrompt.shouldNotBeNull().onSwitchServer()
                authState = AuthState.Unauthed
                val login = models.awaitModel<AppUiModel> { (it.screen as? LoginScreenModel)?.isServerUrlValid == true }
                (login.screen as LoginScreenModel).serverUrl shouldBe "https://other.example"
                login.linkPrompt.shouldBeNull()
                client.user.isAuthenticated() shouldBe false
                client.core.serverUrl shouldBe "https://other.example"
                server.requests
                    .filter { it.url.host == "other.example" }
                    .mapNotNull { it.headers["as-user-session"] }
                    .shouldContainExactly(emptyList())

                // Another one was entered in the end.
                serverUrl = "https://third.example"
                server.session.writeToken("new-token")
                authState = authed
                login.onSelectTab(Routes.Home)
                models.awaitModel<AppUiModel> { it.linkPrompt?.currentServer == "https://third.example" }
                serverUrl = "https://Other.example/"
                models.awaitModel<AppUiModel> { it.screenKeys == listOf("home/home", "home/media/${episode.id}") }
            }
        }

        test("without a session the login of the linked server is only opened after asking") {
            val server = FakeServer(signedIn = false)
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed)) }) { models ->
                links.open("anystream://open/media/title?server=http://192.168.1.5:8888")
                val prompt = models.awaitModel<AppUiModel> { it.linkPrompt != null }.linkPrompt.shouldNotBeNull()
                prompt.currentServer.shouldBeNull()
                prompt.onOpenHere.shouldBeNull()
                delay(100.milliseconds)
                server.requests.size shouldBe 0
                prompt.onSwitchServer()
                val login = models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }
                login.linkPrompt.shouldBeNull()
                (login.screen as LoginScreenModel).serverUrl shouldBe "http://192.168.1.5:8888"
            }
        }

        test("a link replaces the server of a login that is already open") {
            val server = FakeServer(signedIn = false)
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed, serverUrl = SERVER)) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.Login)
                val login = models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }.screen as LoginScreenModel
                login.linkedServer.shouldBeNull()
                login.onServerUrlChanged("https://typed.example")
                links.open("anystream://open/media/title?server=https://other.example")
                models
                    .awaitModel<AppUiModel> { it.linkPrompt != null }
                    .linkPrompt
                    .shouldNotBeNull()
                    .onSwitchServer()
                // Both have to change at once, as the form then takes the address.
                val linked = models.awaitModel<AppUiModel> { (it.screen as? LoginScreenModel)?.linkedServer != null }
                (linked.screen as LoginScreenModel).run {
                    linkedServer shouldBe "https://other.example"
                    serverUrl shouldBe "https://other.example"
                }
            }
        }

        test("the code of another device opens above the player, which stays, and only asks the own server") {
            val server = FakeServer().apply { bodies["$PAIRING/$CODE"] = { json.encodeToString(PairingDevice("Living Room TV")) } }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = SERVER)) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.Player(MediaLinkId("file")))
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }
                links.open(PairingLink(CODE, "https://other.example").toAppUrl())
                val page = models.awaitModel<AppUiModel> { it.pairing is PairingScannerScreenModel.State.Asking }
                page.screenKeys shouldContainExactly listOf("home/home", "home/player/file", "home/pairing-scanner")
                page.showTabs shouldBe false
                page.linkPrompt.shouldBeNull()
                links.pairing.value.shouldBeNull()
                delay(200.milliseconds)
                server.requests.none { it.method == HttpMethod.Post && it.url.encodedPath == "/api/users/session" } shouldBe true
                server.hosts() shouldBe setOf("test.local")

                // The code isn't used again after a restart.
                checkNotNull(page.saveScreens()) shouldNotContain CODE
                page.goBack()
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }
                server.requests.none { it.method == HttpMethod.Delete } shouldBe true
            }
        }

        test("the code of another device needs a login, and is forgotten then") {
            val server = FakeServer(signedIn = false)
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed)) }) { models ->
                links.open(PairingLink(CODE, "https://other.example").toAppUrl())
                val hint = models.awaitModel<AppUiModel> { it.onSignInHintRead != null }
                hint.linkPrompt.shouldBeNull()
                hint.onSignInHintRead!!()
                models.awaitModel<AppUiModel> { it.onSignInHintRead == null }.screenKeys shouldContainExactly listOf("welcome/welcome")
                links.pairing.value.shouldBeNull()
                server.requests.size shouldBe 0
            }
        }

        test("a link waits for a running login, whose session never goes to the linked server") {
            val server = FakeServer(signedIn = false)
            val answer = CompletableDeferred<Unit>()
            server.bodies["/api/users/auth-types"] = { "[]" }
            server.bodies["/api/users/session"] = {
                answer.await()
                server.session.writeToken("new-token")
                val user = UserPublic(UserId("user"), "user", "User")
                json.encodeToString<CreateSessionResponse>(CreateSessionResponse.Success(user, emptySet()))
            }
            val links = DeepLinks()
            val presenter = appUiPresenter(server, deepLinks = links)
            var authState by mutableStateOf<AuthState>(AuthState.Unauthed)
            present({ presenter.model(AppUiProps(authState = authState, serverUrl = SERVER)) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.Login)
                val login = models.awaitModel<AppUiModel> { (it.screen as? LoginScreenModel)?.isServerUrlValid == true }
                (login.screen as LoginScreenModel).onSubmitLogin()
                models.awaitModel<AppUiModel> { (it.screen as? LoginScreenModel)?.isInputLocked == true }
                links.open("anystream://open/media/title?server=https://other.example")
                delay(200.milliseconds)
                (models.value as AppUiModel).linkPrompt.shouldBeNull()

                answer.complete(Unit)
                models.awaitModel<AppUiModel> { it.screenKeys == listOf("home/home") }
                authState = authed
                models.awaitModel<AppUiModel> { it.linkPrompt?.currentServer == SERVER }
                server.hosts() shouldBe setOf("test.local")
            }
        }
    })
