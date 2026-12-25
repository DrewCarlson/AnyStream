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
package anystream.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.models.api.OidcLoginError
import anystream.presentation.auth.login.LoginScreenModel
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class LoginScreenTest {
    @Test
    fun onlyFailedProviderLoginsAreShownAsErrors() =
        runTest {
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            var model by mutableStateOf(
                LoginScreenModel(oidcProviderName = "Provider", onOidcLogin = {}, oidcError = OidcLoginError.NOT_ALLOWED),
            )
            val composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) { LoginScreen(model) }
            }
            try {
                waitUntil { root.all(".as-auth-error").isNotEmpty() }
                assertEquals(OidcLoginError.NOT_ALLOWED.message, root.all(".as-auth-error").single().textContent)

                model = model.copy(oidcError = OidcLoginError.CANCELLED)
                waitUntil { root.all(".as-auth-error").isEmpty() }
                assertContains(root.textContent.orEmpty(), OidcLoginError.CANCELLED.message)
            } finally {
                composition.dispose()
                root.remove()
            }
        }
}
