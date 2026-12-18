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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.ui.profile.ProfilesScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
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

        test("a wrong PIN is emptied and read aloud") {
            val entered = mutableListOf<String>()
            var prompt by mutableStateOf(PinPrompt(profiles.last(), onConfirm = { entered += it }))
            ScreenFixture {
                ProfilesScreen(ProfilesScreenModel.Loaded(profiles, UserId("Owner"), pinPrompt = prompt), {})
            }.use { screen ->
                fun enter(text: String) {
                    screen.fields
                        .single()
                        .config[SemanticsActions.SetText]
                        .action!!(AnnotatedString(text))
                    screen.advance(100.milliseconds)
                }

                fun switch() {
                    screen.node("Switch").config[SemanticsActions.OnClick].action!!()
                    screen.advance(100.milliseconds)
                }
                screen.names shouldContain "PIN of Tom"
                // The keyboard of a TV opens then.
                screen.press(Key.DirectionCenter)
                enter("12x4")
                switch()
                enter("1234")
                switch()
                entered shouldBe listOf("1234")

                prompt = PinPrompt(profiles.last(), error = "The PIN is wrong.", onConfirm = { entered += it })
                screen.advance(100.milliseconds)
                screen.fields
                    .single()
                    .config[SemanticsProperties.EditableText]
                    .text shouldBe ""
                screen.node("The PIN is wrong.").config.getOrNull(SemanticsProperties.LiveRegion) shouldNotBe null
            }
        }
    })
