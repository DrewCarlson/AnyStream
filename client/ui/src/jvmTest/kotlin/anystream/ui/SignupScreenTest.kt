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

import anystream.presentation.auth.signup.SignupScreenModel
import anystream.ui.login.SignupScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SignupScreenTest :
    FunSpec({
        test("the first account needs no invite code") {
            listOf(false, true).forEach { isInvited ->
                val model = SignupScreenModel(isInviteCodeLocked = isInvited)
                ScreenFixture(isTelevision = false, hasTabs = false) { SignupScreen(model, {}) }.use { screen ->
                    screen.names.any { it.startsWith("Not needed for the first account") } shouldBe !isInvited
                }
            }
        }
    })
