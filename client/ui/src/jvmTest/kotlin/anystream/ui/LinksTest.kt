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
package anystream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import anystream.presentation.app.LinkPrompt
import anystream.presentation.auth.login.LoginScreenModel
import anystream.ui.components.LinkPromptDialog
import anystream.ui.components.SignInHintDialog
import anystream.ui.login.LoginScreen
import anystream.ui.media.MediaScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

class LinksTest :
    FunSpec({
        val pressed = mutableListOf<String>()

        fun dialog(
            currentServer: String?,
            isSigningOut: Boolean = false,
        ) = ScreenFixture {
            LinkPromptDialog(
                LinkPrompt(
                    server = "https://other.example",
                    currentServer = currentServer,
                    onSwitchServer = { pressed += "switch" },
                    onOpenHere = currentServer?.let { { pressed += "here" } },
                    onDismiss = { pressed += "cancel" },
                    downloadCount = 1,
                    isSigningOut = isSigningOut,
                ),
            )
        }

        beforeTest { pressed.clear() }

        test("a link to another server is not followed by pressing OK, but every choice can be reached") {
            dialog("https://home.example").use { screen ->
                screen.names.any { "https://other.example" in it && "https://home.example" in it }.shouldBeTrue()
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Sign out and switch"
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Open here"
                screen.press(Key.DirectionCenter)
                pressed shouldBe listOf("cancel", "switch", "here")
            }
        }

        test("signing out for another server tells that saved titles are removed, and that it takes a moment") {
            dialog("https://home.example", isSigningOut = true).use { screen ->
                screen.names.any { "saved on this device" in it }.shouldBeTrue()
                screen.names shouldContain "Signing out…"
                screen.press(Key.DirectionCenter)
                pressed.shouldBeEmpty()
            }
        }

        test("without a session there is nothing to open here") {
            dialog(currentServer = null).use { screen ->
                screen.focused shouldBe "Cancel"
                screen.names shouldNotContain "Open here"
                screen.press(Key.DirectionUp)
                screen.press(Key.DirectionCenter)
                pressed shouldBe listOf("switch")
            }
        }

        test("without a session the code of another device only leads to a hint") {
            var isRead = false
            ScreenFixture { SignInHintDialog { isRead = true } }.use { screen ->
                screen.names shouldContain "Sign in here first"
                screen.focused shouldBe "OK"
                screen.press(Key.DirectionCenter)
                isRead.shouldBeTrue()
            }
        }

        test("an open login shows the server of a link, but never replaces what is typed") {
            var model by mutableStateOf(LoginScreenModel(serverUrl = "https://home.example"))
            ScreenFixture(isTelevision = false, hasTabs = false) { LoginScreen(model, {}) }.use { screen ->
                fun field() = screen.fields.first()

                fun address() = field().config[SemanticsProperties.EditableText].text
                field().config[SemanticsActions.SetText].action!!(AnnotatedString("https://typed.example/"))
                // The model is behind the field, and the client removes the slash.
                listOf("https://typed", "https://typed.example").forEach {
                    model = model.copy(serverUrl = it)
                    screen.advance(100.milliseconds)
                    address() shouldBe "https://typed.example/"
                }

                model = model.copy(serverUrl = "https://other.example", linkedServer = "https://other.example")
                screen.advance(100.milliseconds)
                address() shouldBe "https://other.example"
            }
        }

        test("titles can be shared when their address is known") {
            ScreenFixture { MediaScreen(movieModel, {}, {}, {}, {}) }.use {
                it.click("More")
                it.names shouldNotContain "Copy link"
            }
            ScreenFixture { MediaScreen(movieModel.copy(shareUrl = "https://home.example/media/a"), {}, {}, {}, {}) }.use {
                it.click("More")
                it.names shouldContain "Copy link"
            }
        }
    })
