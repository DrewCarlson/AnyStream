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
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiPresenter
import anystream.presentation.app.AppUiProps
import anystream.presentation.app.AuthState
import anystream.presentation.auth.AuthScreenPresenter
import anystream.presentation.auth.OidcLaunchResult
import anystream.presentation.auth.OidcLauncher
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenPresenter
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.auth.signup.SignupScreenPresenter
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.library.LibraryScreenPresenter
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.profile.ProfileScreenPresenter
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.search.SearchScreenModel.State
import anystream.presentation.search.SearchScreenPresenter
import anystream.presentation.welcome.WelcomeScreenPresenter
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

private val authed = AuthState.Authed(UserPublic(UserId("user"), "user", "User"), emptySet())

class AppUiPresenterTest :
    FunSpec({
        test("the query and results are kept when coming back from details but not for another user") {
            val server = FakeServer()
            server.bodies["/api/search"] = { results("alien") }
            server.bodies["/api/media/alien"] = { details("alien") }
            val presenter = appUiPresenter(server)
            var authState by mutableStateOf<AuthState>(authed)
            present({ presenter.model(AppUiProps(authState = authState)) }) { models ->
                models.awaitModel<AppUiModel>().onNavigateToRoot(Routes.Search)
                val search = models.awaitModel<AppUiModel> { it.screen is SearchScreenModel }
                search.showBottomNavigation shouldBe true
                (search.screen as SearchScreenModel).onQueryChanged("alien")
                models.awaitModel<AppUiModel> { it.hasResults() }

                search.navigate(Routes.Details(MetadataId("alien")))
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }
                search.goBack() shouldBe true
                val back = models.awaitModel<AppUiModel> { it.screen is SearchScreenModel }
                back.hasResults() shouldBe true
                (back.screen as SearchScreenModel).query shouldBe "alien"

                authState = authed.copy(user = UserPublic(UserId("other"), "other", "Other"))
                models.awaitModel<AppUiModel> { (it.screen as? SearchScreenModel)?.query == "" }
            }
            server.searches() shouldContainExactly listOf("alien")
        }

        test("signup is reached from login and leads back to it") {
            val presenter = appUiPresenter(FakeServer(signedIn = false))
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed)) }) { models ->
                val welcome = models.awaitModel<AppUiModel>()
                welcome.navigate(Routes.Login)
                models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }
                welcome.navigate(Routes.SignUp)
                models.awaitModel<AppUiModel> { it.screen is SignupScreenModel }.showBottomNavigation shouldBe false
                welcome.goBack() shouldBe true
                models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }
            }
        }
    })

private fun AppUiModel.hasResults() = (screen as? SearchScreenModel)?.state is State.Loaded

private fun appUiPresenter(server: FakeServer): AppUiPresenter {
    val client = server.client()
    return AppUiPresenter(
        client = client,
        homeScreenPresenter = HomeScreenPresenter(client),
        libraryScreenPresenter = LibraryScreenPresenter(client),
        authScreenPresenter = AuthScreenPresenter(
            client = client,
            signupPresenter = SignupScreenPresenter(client),
            loginPresenter = LoginScreenPresenter(client),
            oidcLauncher = NoOidcLauncher,
        ),
        mediaScreenPresenter = MediaScreenPresenter(client),
        pairingScannerScreenPresenter = PairingScannerScreenPresenter(client),
        profileScreenPresenter = ProfileScreenPresenter(client),
        searchScreenPresenter = SearchScreenPresenter(client),
        welcomeScreenPresenter = WelcomeScreenPresenter(),
    )
}

private object NoOidcLauncher : OidcLauncher {
    override fun observeOidcResult(): Flow<OidcLaunchResult> = emptyFlow()

    override fun launchOidcLogin() = Unit

    override fun onAuthResult(urlString: String): Boolean = false

    override fun clearAuthResult(urlString: String): String = urlString
}
