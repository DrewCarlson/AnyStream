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
package anystream.ui.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleService
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.PasswordResult
import anystream.presentation.account.ScrobblingModel
import anystream.presentation.account.TwoStepModel
import anystream.presentation.account.TwoStepState
import anystream.presentation.app.SettingsPageScreenModel
import anystream.ui.ScreenFixture
import anystream.ui.settings.pages.Changing
import anystream.ui.settings.pages.SettingsPageScreen
import anystream.ui.settings.pages.SettingsSlots
import anystream.ui.settings.pages.page
import anystream.ui.settings.pages.phone
import anystream.ui.settings.pages.screenGroup
import anystream.ui.settings.pages.settings
import anystream.ui.settings.pages.television
import anystream.ui.settings.pages.textsOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AccountSheetsTest :
    FunSpec({
        fun screen(
            isTelevision: Boolean = false,
            account: () -> AccountScreenModel,
        ): ScreenFixture {
            val groups = arrayOf(screenGroup("account.sign-in", "Sign-in"), screenGroup("account.connections", "Connected accounts"))
            val settings = settings(listOf(page("account", "Account", *groups)))
            val content = @Composable {
                SettingsPageScreen(
                    model = SettingsPageScreenModel("account"),
                    settings = settings,
                    onOpen = {},
                    onBackClick = {},
                    slots = SettingsSlots(account = account()),
                )
            }
            return if (isTelevision) television(content) else phone(content = content)
        }

        test("the password is changed in a sheet that stays open when it is wrong") {
            val changes = mutableListOf<Pair<String, String>>()
            val result = Changing<PasswordResult?>(null)
            screen {
                AccountScreenModel(passwordResult = result.value, onChangePassword = { current, new ->
                    changes += current to new
                    result.value = if (current == "right") PasswordResult("Password changed.", true) else PasswordResult("It is incorrect.")
                })
            }.use { screen ->
                screen.click("Change password")
                screen.enterText("wrong", screen.fields.first())
                screen.names.count { it == "This can't be empty." } shouldBe 0
                screen.clickMain("Change password")
                changes shouldBe emptyList()
                screen.names shouldContain "This can't be empty."

                screen.enterText("new password", screen.fields.last())
                screen.clickMain("Change password")
                screen.names shouldContain "It is incorrect."

                screen.enterText("right", screen.fields.first())
                screen.clickMain("Change password")
                screen.fields shouldBe emptyList()
                screen.textsOf("Change password") shouldContain "Password changed."
            }
            changes shouldBe listOf("wrong" to "new password", "right" to "new password")
        }

        test("two-step login goes from the password to the recovery codes in one place") {
            val state = Changing<TwoStepState>(TwoStepState.Off)
            screen {
                AccountScreenModel(
                    hasPassword = false,
                    twoStep = TwoStepModel(
                        state = state.value,
                        onStartSetup = { state.value = TwoStepState.Confirming("ABCDEFGH", "otpauth://totp/AnyStream") },
                        onConfirmSetup = { state.value = TwoStepState.RecoveryCodes(listOf("code-1", "code-2")) },
                        onClose = { state.value = TwoStepState.On(recoveryCodesLeft = 2) },
                    ),
                )
            }.use { screen ->
                screen.textsOf("Two-step login") shouldBe listOf("Two-step login", "Off")
                screen.click("Two-step login")
                screen.enterText("password")
                screen.click("Set up")
                screen.names shouldContain "ABCD EFGH"
                screen.enterText("123456")
                screen.click("Turn on")
                screen.names shouldContain "code-1\ncode-2"
                screen.click("Close")
                screen.names shouldContain "Have you saved the codes?"
                screen.click("Go back")
                screen.clickMain("I've saved them")
                screen.names shouldNotContain "Recovery codes"
                screen.textsOf("Two-step login") shouldBe listOf("Two-step login", "On")
            }
        }

        test("the password is changed with a remote control") {
            val changes = mutableListOf<Pair<String, String>>()
            val result = Changing<PasswordResult?>(null)
            screen(isTelevision = true) {
                AccountScreenModel(passwordResult = result.value, onChangePassword = { current, new ->
                    changes += current to new
                    result.value = if (current == "right") PasswordResult("Password changed.", true) else PasswordResult("It is wrong.")
                })
            }.use { screen ->
                screen.focused shouldBe "Change password"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Current password"
                screen.enterRow("wrong")
                screen.focused shouldBe "Current password"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "New password"
                screen.enterRow("new password")
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Change password"
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.boundsOf("It is wrong.").run { (height > 0 && bottom <= 540) shouldBe true }

                screen.press(Key.DirectionLeft)
                screen.moveTo("Current password", Key.DirectionUp)
                screen.enterRow("right")
                screen.clickMain("Change password")
                screen.advance(1.seconds)
                screen.focused shouldBe "Change password"
                screen.fields shouldBe emptyList()
            }
            changes shouldBe listOf("wrong" to "new password", "right" to "new password")
        }

        test("two-step login is set up with a remote control") {
            val state = Changing<TwoStepState>(TwoStepState.Off)
            screen(isTelevision = true) {
                AccountScreenModel(
                    hasPassword = false,
                    twoStep = TwoStepModel(
                        state = state.value,
                        onStartSetup = { state.value = TwoStepState.Confirming("ABCDEFGH", "otpauth://totp/AnyStream") },
                        onConfirmSetup = { state.value = TwoStepState.RecoveryCodes(listOf("AAAA-BBBB", "CCCC-DDDD")) },
                        onClose = { state.value = TwoStepState.On(recoveryCodesLeft = 2) },
                    ),
                )
            }.use { screen ->
                screen.focused shouldBe "Two-step login"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Your password"
                screen.enterFocused("password")
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Set up"
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.names shouldContain "QR code for your authenticator app"
                screen.names shouldContain "ABCD EFGH"
                screen.focused shouldBe "Code from the app"
                screen.enterFocused("123456")
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Turn on"
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.names shouldContain "AAAA-BBBB\nCCCC-DDDD"
                screen.focused shouldBe "I've saved them"
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.focused shouldBe "Two-step login"
            }
        }

        test("an account is connected and disconnected") {
            val tokens = mutableListOf<String>()
            val removed = mutableListOf<ScrobbleService>()
            val connecting = Changing<ScrobbleService?>(null)
            screen {
                AccountScreenModel(
                    scrobbling = ScrobblingModel(
                        connections = listOf(
                            ScrobbleConnection(ScrobbleService.TRAKT, accountName = "kim"),
                            ScrobbleConnection(ScrobbleService.LISTENBRAINZ),
                        ),
                        connecting = connecting.value,
                        onConnect = { connecting.value = it },
                        onEnterToken = {
                            tokens += it
                            connecting.value = null
                        },
                        onCancel = { connecting.value = null },
                        onDisconnect = { removed += it },
                    ),
                )
            }.use { screen ->
                screen.names shouldContainInOrder listOf("Connected accounts", "Trakt", "ListenBrainz")
                screen.click("ListenBrainz")
                screen.enterText(" token ")
                screen.click("Connect")
                screen.click("Trakt")
                screen.click("Disconnect")
                removed shouldBe emptyList()
                screen.clickMain("Disconnect")
            }
            tokens shouldBe listOf("token")
            removed shouldBe listOf(ScrobbleService.TRAKT)
        }

        test("the address of a service is shown when no browser opens") {
            val url = "https://example.org/activate"
            val scrobbling = ScrobblingModel(
                connections = listOf(ScrobbleConnection(ScrobbleService.TRAKT)),
                connecting = ScrobbleService.TRAKT,
                login = ScrobbleLogin("login", url, code = "ABCD", intervalSeconds = 5),
            )
            listOf(true, false).forEach { hasBrowser ->
                val opened = mutableListOf<String>()
                val browser = object : UriHandler {
                    override fun openUri(uri: String) {
                        opened += uri
                        require(hasBrowser) { "No browser" }
                    }
                }
                phone {
                    CompositionLocalProvider(LocalUriHandler provides browser) { ScrobblingRows(scrobbling) }
                }.use { screen ->
                    screen.names shouldNotContain url
                    screen.clickMain("Open Trakt")
                    opened shouldBe listOf(url)
                    (url in screen.names) shouldBe !hasBrowser
                    ("QR code for Trakt" in screen.names) shouldBe !hasBrowser
                    screen.names shouldContain "ABCD"
                }
            }
        }
    })

/** A TV opens its keyboard with OK. */
private fun ScreenFixture.enterFocused(text: String) {
    press(Key.DirectionCenter)
    enterText(text, checkNotNull(focusedNode))
}

/** On a TV each field of a form is on a page of its own. */
private fun ScreenFixture.enterRow(text: String) {
    press(Key.DirectionCenter)
    enterFocused(text)
    press(Key.DirectionDown)
    focused shouldBe "Done"
    press(Key.DirectionCenter)
}

/** The button of the sheet, which can have the name of the row below it. */
private fun ScreenFixture.clickMain(name: String) {
    val button = nodes.last { node -> node.config.getOrNull(SemanticsActions.OnClick) != null && textOf(node) == name }
    button.config[SemanticsActions.OnClick].action.shouldNotBeNull()() shouldBe true
    advance(500.milliseconds)
}

private fun textOf(node: SemanticsNode): String? =
    node.config
        .getOrNull(SemanticsProperties.Text)
        ?.firstOrNull()
        ?.text
