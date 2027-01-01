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
package anystream.ui

import anystream.models.ServerValidation
import anystream.models.api.OidcLoginError
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.ui.login.LoginScreen
import anystream.ui.login.SignupScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

class SignupScreenTest :
    FunSpec({
        test("the first account needs no invite code") {
            listOf(false, true).forEach { isInvited ->
                val model = SignupScreenModel(isInviteCodeLocked = isInvited)
                ScreenFixture(isTelevision = false, hasTabs = false) { SignupScreen(model, {}) }.use { screen ->
                    screen.names.any { it.startsWith("Leave blank for the first account") } shouldBe !isInvited
                }
            }
        }

        test("both screens tell why there is no server at an address") {
            val addresses = mapOf(
                "test.local:3000" to "The address has to start with http:// or https://.",
                "http://test.local" to "Can't find an AnyStream server at this address.",
                "Http://test.local" to "Can't find an AnyStream server at this address.",
            )
            for ((address, reason) in addresses) {
                val login = LoginScreenModel(serverUrl = address, serverValidation = ServerValidation.INVALID)
                ScreenFixture(isTelevision = false, hasTabs = false) { LoginScreen(login, {}) }.use { it.names shouldContain reason }
                val signup = SignupScreenModel(serverUrl = address, serverValidation = ServerValidation.INVALID)
                ScreenFixture(isTelevision = false, hasTabs = false) { SignupScreen(signup, {}) }.use { it.names shouldContain reason }
            }
        }

        test("both screens tell why a login with the provider failed") {
            val error = OidcLoginError.NOT_ALLOWED
            val login = LoginScreenModel(oidcProviderName = "Provider", onOidcLogin = {}, oidcError = error)
            ScreenFixture(isTelevision = false, hasTabs = false) { LoginScreen(login, {}) }.use { screen ->
                screen.names shouldContain error.message
            }
            ScreenFixture(isTelevision = false, hasTabs = false) { SignupScreen(SignupScreenModel(oidcError = error), {}) }.use { screen ->
                screen.names shouldContain error.message
            }
        }
    })
