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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import anystream.presentation.app.SignOutModel
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.ui.forms.Device
import anystream.ui.forms.show
import anystream.ui.profile.ProfilesScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldEndWith
import kotlin.time.Duration.Companion.milliseconds

class ProfilesScreenTest :
    FunSpec({
        fun profile(
            name: String,
            hasPin: Boolean = false,
        ) = Profile(UserPublic(UserId(name), name, name, isManaged = name != "Owner"), hasPin = hasPin)
        val profiles = listOf(profile("Owner"), profile("Lea"), profile("Tom", hasPin = true))

        test("a remote starts at the profile in use and reaches the others") {
            val selected = mutableListOf<String>()
            val model = ProfilesScreenModel.Loaded(profiles, UserId("Lea"), onSelect = { selected += it.user.displayName })
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionLeft, times = 2)
                screen.press(Key.DirectionCenter)
                selected shouldBe listOf("Tom", "Owner")
                screen.node("Tom").config[SemanticsProperties.Text].map { it.text } shouldContain "Needs a PIN"
                screen.node("Lea").config.getOrNull(SemanticsProperties.Selected) shouldBe true
                screen.node("Tom").config.getOrNull(SemanticsProperties.Selected) shouldBe false
            }
        }

        test("only an open app has a way back, also while the profiles are loaded") {
            Device.entries.forEach { device ->
                device.show { ProfilesScreen(ProfilesScreenModel.Loading(), {}) }.use { screen ->
                    screen.names shouldContain "Who's watching?"
                }
                device.show { ProfilesScreen(ProfilesScreenModel.Loading(SignOutModel()), {}) }.use { screen ->
                    screen.names shouldNotContain "Back"
                }
            }
        }

        test("at the start signing out is always possible, also beside the PIN of a single profile") {
            Device.entries.forEach { device ->
                var signOuts = 0
                val signOut = SignOutModel(onSignOut = { signOuts++ })
                val owner = profile("Owner", hasPin = true)
                val single = ProfilesScreenModel.Loaded(listOf(owner), owner.user.id, pinPrompt = PinPrompt(owner), signOut = signOut)
                val several = ProfilesScreenModel.Loaded(profiles, owner.user.id, signOut = signOut)
                val offline = ProfilesScreenModel.LoadingFailed("Couldn't reach your server.", {}, signOut)
                listOf(single, several, offline).forEach { model ->
                    device.show { ProfilesScreen(model, {}) }.use { screen ->
                        screen.names shouldNotContain "Back"
                        screen.click("Sign out")
                        screen.names shouldContain "Sign out?"
                    }
                }
                signOuts shouldBe 0
            }
        }

        test("a PIN is entered with the digits of a remote or a keyboard") {
            val entered = mutableListOf<String>()
            val prompt = PinPrompt(profiles.last(), onConfirm = { entered += it })
            val model = ProfilesScreenModel.Loaded(profiles, UserId("Tom"), pinPrompt = prompt)
            Device.TELEVISION.show { ProfilesScreen(model, {}) }.use { screen ->
                listOf(Key.One, Key.NumPad2, Key.Three, Key.NumPad4).forEach { screen.press(it) }
                screen.press(Key.DirectionCenter)
                entered shouldBe listOf("1234")
                // OK on the digit that has the focus still enters it.
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                entered.size shouldBe 1
                screen.click("Switch")
                entered.last() shouldBe "12342"
            }
        }

        test("a wrong PIN is emptied and read aloud") {
            Device.entries.forEach { device ->
                val entered = mutableListOf<String>()
                var prompt by mutableStateOf(PinPrompt(profiles.last(), onConfirm = { entered += it }))
                device
                    .show {
                        ProfilesScreen(ProfilesScreenModel.Loaded(profiles, UserId("Owner"), pinPrompt = prompt), {})
                    }.use { screen ->
                        val hasPad = device == Device.TELEVISION

                        fun isEmpty() =
                            if (hasPad) {
                                "PIN, 0 digits" in screen.names
                            } else {
                                screen.fields
                                    .single()
                                    .config[SemanticsProperties.EditableText]
                                    .text
                                    .isEmpty()
                            }

                        fun enter(pin: String) = if (hasPad) pin.forEach { screen.click(it.toString()) } else screen.enterText(pin)
                        screen.names shouldContain "PIN for Tom"
                        enter("12")
                        screen.click("Switch")
                        entered.shouldBeEmpty()
                        screen.names shouldContain "Enter 4 to 8 digits"
                        enter("1234")
                        isEmpty() shouldBe false
                        screen.click("Switch")

                        prompt = PinPrompt(profiles.last(), error = "Incorrect PIN.", onConfirm = { entered += it })
                        screen.advance(100.milliseconds)
                        isEmpty() shouldBe true
                        screen.node("Incorrect PIN.").config.getOrNull(SemanticsProperties.LiveRegion) shouldNotBe null
                        entered.single() shouldEndWith "1234"
                    }
            }
        }
    })
