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
package anystream.presentation.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.SignedIn
import anystream.presentation.core.Presenter
import anystream.presentation.profile.StartScreenPresenter
import anystream.presentation.profile.StartScreenProps
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

private const val START_KEY = "start"

@SingleIn(AppScope::class)
@Inject
class AppPresenter(
    private val appUiPresenter: AppUiPresenter,
    private val client: AnyStreamClient,
    private val startScreenPresenter: StartScreenPresenter,
) : Presenter<AppProps, AppModel> {
    @Composable
    override fun model(props: AppProps): AppModel {
        val signedIn by client.user.signedIn.collectAsState(client.user.signedIn())
        val current = signedIn
        val authState = if (current == null) AuthState.Unauthed else AuthState.Authed(current.user, current.permissions)
        // The other screens may not have been there yet.
        var hadUser by remember { mutableStateOf(false) }
        if (current != null && !hadUser) hadUser = true
        // The web client has pages outside of this presenter, and does both for all of them.
        if (props.externalRouter == null) {
            LaunchedEffect(Unit) { client.household.keepKnown() }
            if (current != null && !current.gate.isOpen) {
                return AppModel(startModel(current, props), authState)
            }
        }
        val serverUrl by client.core.serverUrlFlow.collectAsState()
        val appUiModel = appUiPresenter.model(
            AppUiProps(
                serverUrl = serverUrl,
                externalRoute = props.externalRoute,
                externalRouter = props.externalRouter,
                authState = authState,
                inviteCode = props.inviteCode,
                savedScreens = props.savedScreens,
                onRequestSent = props.onRequestSent,
                isVisible = props.isVisible,
                coveringRoute = props.coveringRoute,
                isSignedOut = hadUser && current == null,
            ),
        )
        return AppModel(
            appUiModel = appUiModel,
            authState = authState,
        )
    }

    /** Without the presenter of all other screens, so that links and whatever else opens something wait. */
    @Composable
    private fun startModel(
        signedIn: SignedIn,
        props: AppProps,
    ) = AppUiModel(
        screen = key(signedIn.user.id) { startScreenPresenter.model(StartScreenProps()) },
        showTabs = false,
        selectedTab = Routes.Home,
        screenKeys = listOf(START_KEY),
        openScreenKeys = setOf(START_KEY),
        onSelectTab = {},
        navigate = {},
        replace = {},
        goBack = {},
        saveScreens = { props.savedScreens },
        isAtStart = true,
    )
}
