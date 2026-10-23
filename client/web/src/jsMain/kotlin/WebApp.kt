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
package anystream

import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import anystream.client.AnyStreamClient
import anystream.components.Navbar
import anystream.components.SideMenu
import anystream.components.Toaster
import anystream.components.ToasterContainer
import anystream.di.JsAppGraph
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.app.AppProps
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.routing.Routes
import anystream.routing.WebRouter
import anystream.screens.*
import anystream.screens.admin.SystemSettingsScreen
import anystream.screens.settings.SettingsScreen
import anystream.state.LocalMediaImageVersions
import anystream.state.MediaImageVersions
import app.softwork.routingcompose.BrowserRouter
import app.softwork.routingcompose.Router
import io.ktor.http.Url
import kotlinx.browser.window
import kotlinx.coroutines.flow.*
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLDivElement

val playerMediaLinkId = MutableStateFlow<MediaLinkId?>(null)
val LocalAnyStreamClient =
    compositionLocalOf<AnyStreamClient> { error("AnyStream client not provided") }

/**
 * Drives [AnyStreamClient.notifications] from the user's auth state: starts
 * the WebSocket once authenticated, stops it on logout. Without this gate
 * the client would dial `/api/ws/notifications` while logged out and the
 * server would close each handshake, looping at the backoff floor.
 */
@Composable
private fun ManageNotificationsClient(client: AnyStreamClient) {
    val authed by client.user.authenticated.collectAsState(client.user.isAuthenticated())
    LaunchedEffect(authed) {
        if (authed) client.notifications.start() else client.notifications.stop()
    }
}

fun webApp(appGraph: JsAppGraph) =
    renderComposable(rootElementId = "root") {
        Div(
            attrs = {
                id("main-panel")
                classes("d-flex", "flex-column", "h-100", "w-100")
            },
        ) {
            val backgroundUrl by backdropImageUrl.collectAsState(null)
            var visible by remember { mutableStateOf(false) }
            val actualBackgroundUrl by produceState(backgroundUrl, backgroundUrl) {
                visible = backgroundUrl != null
                value = backgroundUrl ?: value
            }

            Div(
                {
                    classes("position-absolute", "h-100", "w-100", "fade-in")
                    style {
                        opacity(if (visible) 0.1 else 0)
                        if (actualBackgroundUrl != null) {
                            backgroundImage("url('$actualBackgroundUrl')")
                        }
                        backgroundPosition("center center")
                        backgroundSize("cover")
                        backgroundRepeat("no-repeat")
                        property("pointer-events", "none")
                    }
                },
            )

            val toaster = remember { Toaster() }
            val imageVersions = remember { MediaImageVersions() }
            imageVersions.Bind(appGraph.client)
            ManageNotificationsClient(appGraph.client)
            CompositionLocalProvider(
                LocalAnyStreamClient provides appGraph.client,
                LocalMediaImageVersions provides imageVersions,
            ) {
                ToasterContainer(toaster) {
                    ContentContainer(appGraph = appGraph)
                }
            }
        }
    }

@Composable
private fun ContentContainer(appGraph: JsAppGraph) {
    val client = appGraph.client
    var currentRoute by remember { mutableStateOf<Routes>(Routes.Home) }
    var isWebExclusiveRoute by remember { mutableStateOf(false) }
    BrowserRouter("/") {
        route("home") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.Home }
        }
        route("login") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.Login }
        }
        route("signup") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.SignUp }
        }
        route("library") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Library(LibraryId(id)) }
            noMatch { redirect("/home") }
        }
        route("requests") {
            noMatch {
                isWebExclusiveRoute = true
                ScreenContainer(client) { DownloadsScreen() }
            }
        }
        route("downloads") {
            noMatch { redirect("/requests") }
        }
        route("search") {
            noMatch {
                isWebExclusiveRoute = true
                ScreenContainer(client) { SearchScreen() }
            }
        }
        route("settings") {
            string { subScreen ->
                isWebExclusiveRoute = true
                ScreenContainer(client) {
                    SettingsScreen(subScreen)
                }
            }
            noMatch { redirect("/settings/server") }
        }
        route("admin") {
            route("settings") {
                noMatch {
                    isWebExclusiveRoute = true
                    ScreenContainer(client) { SystemSettingsScreen() }
                }
            }
            noMatch { redirect("/settings/activity") }
        }
        route("media") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Details(MetadataId(id)) }
            noMatch { redirect("/home") }
        }
        noMatch { redirect(if (client.user.isAuthenticated()) "/home" else "/login") }

        val launchInviteCode = remember { Url(window.location.href).parameters["inviteCode"] }
        val webRouter = WebRouter(Router.current)
        val appModel = appGraph.appPresenter.model(
            AppProps(
                inviteCode = launchInviteCode,
                externalRouter = webRouter,
                externalRoute = currentRoute,
            ),
        )

        if (!isWebExclusiveRoute) {
            when (val screenModel = appModel.appUiModel.screen) {
                is LoginScreenModel -> {
                    ScreenContainer(client, {}) {
                        LoginScreen(screenModel)
                    }
                }

                is SignupScreenModel -> {
                    ScreenContainer(client, {}) {
                        SignupScreen(screenModel)
                    }
                }

                is HomeScreenModel -> {
                    ScreenContainer(client) { HomeScreen(screenModel) }
                }

                is MediaScreenModel -> {
                    ScreenContainer(client) { MediaScreen(screenModel) }
                }

                is LibraryScreenModel -> {
                    ScreenContainer(client) { LibraryScreen(screenModel) }
                }

                else -> {}
            }
        }
        val metadataId by playerMediaLinkId.collectAsState()
        metadataId?.let { PlayerScreen(it) }
    }
}

@Composable
private fun ScreenContainer(
    client: AnyStreamClient,
    menu: @Composable () -> Unit = { SideMenu() },
    content: ContentBuilder<HTMLDivElement>,
) {
    val authRoutes = remember { listOf("/signup", "/login") }
    val isAuthenticated by client.user.authenticated.collectAsState(client.user.isAuthenticated())
    val router = Router.current
    val currentPath by router.getPath("/")

    Div(
        {
            classes(
                "d-flex",
                "flex-row",
                "flex-grow-1",
                "flex-shrink-1",
                "overflow-hidden",
            )
            style {
                flexBasis("auto")
            }
        },
    ) {
        menu()

        Div(
            {
                classes("vstack", "w-100")
                style { overflowX("hidden") }
            },
        ) {
            Navbar()
            content()
        }
    }

    remember(isAuthenticated, currentPath) {
        if (!isAuthenticated && !authRoutes.any { currentPath.startsWith(it) }) {
            router.navigate("/login")
        }
    }
}
