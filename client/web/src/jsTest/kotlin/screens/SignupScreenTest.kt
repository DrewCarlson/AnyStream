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

import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.Test
import kotlin.test.assertEquals

class SignupScreenTest {
    @Test
    fun theFirstAccountNeedsNoInviteCode() =
        runTest {
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            val composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) { SignupScreen(SignupScreenModel()) }
            }
            try {
                waitUntil { root.all(".as-auth-field-hint").isNotEmpty() }
                assertEquals(
                    "Ask your server administrator for a code. The first account doesn't need one and becomes the administrator.",
                    root.all(".as-auth-field-hint").single().textContent,
                )
            } finally {
                composition.dispose()
                root.remove()
            }
        }
}
