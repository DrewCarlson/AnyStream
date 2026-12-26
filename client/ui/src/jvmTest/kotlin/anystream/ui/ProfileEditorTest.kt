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
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import anystream.presentation.profile.AddAccountModel
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfileDraft
import anystream.presentation.profile.ProfileEditorModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.ui.profile.ProfilesScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.milliseconds

private const val BACK = "Return to previous screen"

class ProfileEditorTest :
    FunSpec({
        val owner = Profile(UserPublic(UserId("owner"), "owner", "Owner"), hasPin = false)
        val lea = Profile(UserPublic(UserId("lea"), "lea", "Lea", isManaged = true), hasPin = true, limits = ContentAccess.All)
        val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")

        test("profiles are only changed after choosing to") {
            val log = mutableListOf<String>()
            val model = ProfilesScreenModel.Loaded(
                profiles = listOf(owner, lea),
                currentUserId = owner.user.id,
                onSelect = { log += "select ${it.user.displayName}" },
                onEdit = { log += "edit ${it.user.displayName}" },
                onAdd = { log += "add" },
                onAddAccount = { log += "add account" },
            )
            ScreenFixture(isTelevision = false, hasTabs = false) { ProfilesScreen(model, onBackClick = { log += "back" }) }.use { screen ->
                screen.names shouldNotContain "Add profile"
                screen.click("Lea")
                screen.click("Edit profiles")
                screen.click("Lea")
                screen.click("Add profile")
                screen.click("New profile")
                screen.click("Add profile")
                screen.click("Add existing account")
                screen.click(BACK)
                screen.names shouldContain "Who's watching?"
                screen.click(BACK)
                log shouldBe listOf("select Lea", "edit Lea", "add", "add account", "back")
            }
        }

        test("who has no other profiles can add one at once, but managed profiles can't") {
            fun names(user: Profile): List<String> =
                ScreenFixture { ProfilesScreen(ProfilesScreenModel.Loaded(listOf(user), user.user.id), {}) }.use { it.names }
            names(owner) shouldContain "Add profile"
            names(lea).run {
                this shouldNotContain "Add profile"
                this shouldNotContain "Edit profiles"
            }
        }

        test("an account can only be removed by others, but changes itself") {
            val anna = Profile(UserPublic(UserId("anna"), "anna", "Anna"), hasPin = true, addedTo = "Owner")
            listOf(false to "Remove from household", true to "Leave household").forEach { (isOwn, action) ->
                val log = mutableListOf<String>()
                val editor = ProfileEditorModel(anna, ProfileDraft(anna), isOwn = isOwn, onRemoveAccount = { log += "removed" })
                val model = ProfilesScreenModel.Loaded(listOf(owner, anna), if (isOwn) anna.user.id else owner.user.id, editor = editor)
                ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                    ("Change PIN" in screen.names) shouldBe isOwn
                    screen.names shouldNotContain "Delete profile"
                    screen.click(action)
                    screen.click(if (isOwn) "Leave" else "Remove")
                    log shouldBe listOf("removed")
                }
            }
        }

        test("the other person learns what the PIN of their account is for") {
            val model = ProfilesScreenModel.Loaded(listOf(owner), owner.user.id, addAccount = AddAccountModel(needsPin = true))
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                screen.names shouldContain "Choose a PIN that others in the household need to switch to this account."
            }
        }

        test("a remote returns to the profile that was edited") {
            var model by mutableStateOf(ProfilesScreenModel.Loaded(listOf(owner, lea), owner.user.id))
            model = model.copy(
                onEdit = { model = model.copy(editor = ProfileEditorModel(it, ProfileDraft(it))) },
            )
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                screen.moveTo("Edit profiles", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Done"
                screen.click("Lea")
                (SemanticsProperties.EditableText in screen.focusedNode.shouldNotBeNull().config) shouldBe true
                model = model.copy(editor = null)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Lea"
            }
        }

        test("everything about a profile can be changed") {
            val log = mutableListOf<String>()
            var editor by mutableStateOf(ProfileEditorModel(lea, ProfileDraft(lea), listOf(movies)))
            editor = editor.copy(
                onDraftChange = { change -> editor = editor.copy(draft = change(editor.draft)) },
                onSave = { log += "save" },
                onChangePin = { log += "PIN" },
                onRemovePin = { log += "no PIN" },
                onDelete = { log += "delete" },
                onClose = { log += "close" },
            )
            ScreenFixture(isTelevision = false, hasTabs = false) {
                ProfilesScreen(
                    ProfilesScreenModel.Loaded(
                        profiles = listOf(owner, lea),
                        currentUserId = owner.user.id,
                        onShowViewingTime = { log += "time" },
                        editor = editor,
                    ),
                    onBackClick = { log += "back" },
                )
            }.use { screen ->
                screen.enterText("Tom")
                screen.enterText("x".repeat(30))
                editor.draft.name shouldBe "Tom"
                screen.click("Teal")
                screen.node("Teal").config.getOrNull(SemanticsProperties.Selected) shouldBe true
                screen.names shouldNotContain "Movies"
                screen.click("All libraries")
                screen.click("Movies")
                editor.draft shouldBe ProfileDraft("Tom", AvatarColor.TEAL, ContentAccess(emptySet()))

                editor = editor.copy(error = "The change couldn't be saved.")
                screen.advance(100.milliseconds)
                screen.node("The change couldn't be saved.").config.getOrNull(SemanticsProperties.LiveRegion) shouldNotBe null
                screen.click("Save")
                screen.click("Change PIN")
                screen.click("Remove PIN")
                screen.click("Viewing time")
                screen.click("Delete profile")
                log shouldNotContain "delete"
                screen.names shouldContain "Delete Lea?"
                screen.click("Delete")
                screen.click(BACK)
                log shouldBe listOf("save", "PIN", "no PIN", "time", "delete", "close")
            }
        }

        test("a new PIN is kept when it couldn't be saved") {
            var prompt by mutableStateOf(PinPrompt(lea))
            ScreenFixture {
                val editor = ProfileEditorModel(lea, ProfileDraft(lea), newPin = prompt)
                ProfilesScreen(ProfilesScreenModel.Loaded(listOf(owner, lea), owner.user.id, editor = editor), {})
            }.use { screen ->
                screen.names shouldContain "New PIN for Lea"

                fun pin() = screen.fields.last().config
                screen.press(Key.DirectionCenter)
                screen.enterText("1234", screen.fields.last())
                val entered = pin()[SemanticsProperties.EditableText].text
                // Screen readers get this text too.
                entered shouldBe "••••"
                prompt = PinPrompt(lea, error = "The change couldn't be saved.")
                screen.advance(100.milliseconds)
                pin()[SemanticsProperties.EditableText].text shouldBe entered
            }
        }
    })
