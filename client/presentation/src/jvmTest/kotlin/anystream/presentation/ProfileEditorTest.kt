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
package anystream.presentation

import anystream.client.json
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AddAccountBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.HouseholdError
import anystream.models.api.MANAGED_PROFILES_MAX
import anystream.models.api.PROFILE_NAME_LENGTH_MAX
import anystream.models.api.PinBody
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.presentation.profile.AddAccountModel
import anystream.presentation.profile.ProfileDraft
import anystream.presentation.profile.ProfileEditorModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.ProfilesScreenProps
import anystream.presentation.profile.label
import anystream.presentation.profile.maxAgeOptions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.StateFlow

private const val PROFILES = "/api/household/profiles"

class ProfileEditorTest :
    FunSpec({
        val owner = Profile(UserPublic(UserId("user"), "user", "User"), hasPin = true)
        val child = Profile(
            user = UserPublic(UserId("child"), "child", "Child", isManaged = true),
            hasPin = false,
            limits = ContentAccess(maxAge = 12),
        )

        fun server(vararg profiles: Profile) =
            FakeServer().apply {
                bodies[PROFILES] = {
                    if (requests.last().method == HttpMethod.Post) {
                        json.encodeToString(child)
                    } else {
                        json.encodeToString(profiles.toList())
                    }
                }
                bodies["$PROFILES/child"] = { "" }
                bodies["$PROFILES/child/pin"] = { "" }
            }

        fun FakeServer.presentProfiles(block: suspend (StateFlow<Any>) -> Unit) {
            val presenter = ProfilesScreenPresenter(client())
            present({ presenter.model(ProfilesScreenProps(onSwitched = {})) }, block)
        }

        suspend fun StateFlow<Any>.awaitEditor(predicate: (ProfileEditorModel) -> Boolean = { true }) =
            awaitModel<ProfilesScreenModel.Loaded> { it.editor?.let(predicate) == true }.editor.shouldNotBeNull()

        fun FakeServer.changes(method: HttpMethod) = requests.filter { it.method == method }

        fun HttpRequestData.text() = (body as TextContent).text

        test("a new profile is kept while the server refuses it") {
            val server = server(owner)
            server.presentProfiles { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onAdd()
                val opened = models.awaitEditor()
                opened.canSave shouldBe false
                opened.isManaged shouldBe true
                val draft = ProfileDraft(" Lea ", AvatarColor.TEAL, ContentAccess(maxAge = 6))
                opened.onDraftChange(draft)
                server.statuses[PROFILES] = HttpStatusCode.Conflict
                models.awaitEditor { it.canSave }.onSave()
                val refused = models.awaitEditor { it.error != null && !it.isBusy }
                refused.error shouldBe "You can only have $MANAGED_PROFILES_MAX profiles. Delete one first."
                refused.draft shouldBe draft
                server.statuses.remove(PROFILES)
                refused.onSave()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.editor == null }
            }
            json.decodeFromString<ProfileBody>(server.changes(HttpMethod.Post).last().text()) shouldBe
                ProfileBody("Lea", AvatarColor.TEAL, ContentAccess(maxAge = 6))
        }

        test("limits are only sent when they were changed") {
            val server = server(owner, child)
            server.presentProfiles { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onEdit(child)
                val opened = models.awaitEditor()
                opened.draft shouldBe ProfileDraft("Child", null, ContentAccess(maxAge = 12))
                opened.onDraftChange(opened.draft.copy(name = "Lea"))
                server.statuses["$PROFILES/child"] = HttpStatusCode.InternalServerError
                models.awaitEditor { it.draft.name == "Lea" }.onSave()
                val failed = models.awaitEditor { it.error != null && !it.isBusy }
                failed.draft.name shouldBe "Lea"
                server.statuses.clear()
                failed.onSave()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.editor == null }.onEdit(child)
                val again = models.awaitEditor()
                again.onDraftChange(again.draft.copy(limits = ContentAccess.All))
                models.awaitEditor { it.draft.limits == ContentAccess.All }.onSave()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.editor == null }
            }
            server.changes(HttpMethod.Put).map { json.decodeFromString<ProfileBody>(it.text()) } shouldBe listOf(
                ProfileBody("Lea"),
                ProfileBody("Lea"),
                ProfileBody("Child", access = ContentAccess.All),
            )
        }

        test("a PIN is set without losing the draft") {
            val server = server(owner, child)
            server.presentProfiles { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onEdit(child)
                val opened = models.awaitEditor()
                opened.onDraftChange(opened.draft.copy(name = "Lea"))
                opened.onChangePin()
                server.statuses["$PROFILES/child/pin"] = HttpStatusCode.InternalServerError
                models
                    .awaitEditor { it.newPin != null }
                    .newPin
                    .shouldNotBeNull()
                    .onConfirm("1234")
                val failed = models.awaitEditor { it.newPin?.error != null && !it.isBusy }
                server.statuses.clear()
                server.bodies[PROFILES] = {
                    json.encodeToString(listOf(owner, Profile(child.user, hasPin = true, limits = child.limits)))
                }
                failed.newPin.shouldNotBeNull().onConfirm("1234")
                val changed = models.awaitEditor { it.newPin == null && it.profile?.hasPin == true && !it.isBusy }
                changed.draft.name shouldBe "Lea"

                server.statuses["$PROFILES/child/pin"] = HttpStatusCode.InternalServerError
                changed.onRemovePin()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.message != null }.onMessageShown()
                server.statuses.clear()
                server.bodies[PROFILES] = { json.encodeToString(listOf(owner, child)) }
                models.awaitEditor { !it.isBusy }.onRemovePin()
                models.awaitEditor { it.profile?.hasPin == false }
            }
            server.changes(HttpMethod.Put).map { json.decodeFromString<PinBody>(it.text()).pin } shouldBe
                listOf("1234", "1234", null, null)
        }

        test("a deleted profile is gone") {
            val server = server(owner, child)
            server.presentProfiles { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onEdit(child)
                val opened = models.awaitEditor()
                server.bodies[PROFILES] = { json.encodeToString(listOf(owner)) }
                opened.onDelete()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.editor == null && it.profiles.size == 1 }
            }
            server.changes(HttpMethod.Delete).map { it.url.encodedPath } shouldBe listOf("$PROFILES/child")
        }

        test("users change their own profile, but don't limit it") {
            val server = server(owner, child)
            server.presentProfiles { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onEdit(owner)
                models.awaitEditor().run {
                    isManaged shouldBe false
                    copy(draft = draft.copy(name = "x".repeat(PROFILE_NAME_LENGTH_MAX + 1))).canSave shouldBe false
                    onClose()
                }
                models.awaitModel<ProfilesScreenModel.Loaded> { it.editor == null }
            }
        }

        test("the first profile is created together with a PIN for the user") {
            val server = server(Profile(owner.user, hasPin = false))
            server.presentProfiles { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onAdd()
                val asked = models.awaitModel<ProfilesScreenModel.Loaded> { it.ownPin != null }
                asked.editor.shouldBeNull()
                asked.ownPin.shouldNotBeNull().onConfirm("1234")
                val opened = models.awaitEditor()
                opened.onDraftChange(ProfileDraft("Lea"))
                models.awaitEditor { it.canSave }.onSave()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.editor == null && it.ownPin == null }
            }
            server.changes(HttpMethod.Put).size shouldBe 0
            json.decodeFromString<ProfileBody>(server.changes(HttpMethod.Post).single().text()).ownerPin shouldBe "1234"
        }

        test("an account is added with its password, and with a PIN and code when it needs them") {
            val server = server(owner)
            val answers = listOf(
                HouseholdError(HouseholdError.Reason.PIN_REQUIRED),
                HouseholdError(
                    HouseholdError.Reason.LOGIN_REFUSED,
                    CreateSessionResponse.Error(codeError = CreateSessionResponse.CodeError.REQUIRED),
                ),
                HouseholdError(HouseholdError.Reason.HAS_PROFILES),
            )
            val path = "/api/household/accounts"
            server.statuses[path] = HttpStatusCode.Conflict
            server.bodies[path] = { json.encodeToString(answers[server.changes(HttpMethod.Post).size - 1]) }
            server.presentProfiles { models ->
                suspend fun awaitForm(predicate: (AddAccountModel) -> Boolean) =
                    models
                        .awaitModel<ProfilesScreenModel.Loaded> { it.addAccount?.let(predicate) == true }
                        .addAccount
                        .shouldNotBeNull()
                models.awaitModel<ProfilesScreenModel.Loaded>().onAddAccount()
                awaitForm { !it.canAdd }.run { onDraftChange(draft.copy(username = "anna", password = "secret")) }
                awaitForm { it.canAdd }.onAdd()
                awaitForm { it.needsPin && !it.isBusy }.run {
                    canAdd shouldBe false
                    onDraftChange(draft.copy(pin = "1234"))
                }
                awaitForm { it.canAdd }.onAdd()
                awaitForm { it.needsCode && !it.isBusy }.run { onDraftChange(draft.copy(code = "123456")) }
                awaitForm { it.canAdd }.onAdd()
                val refused = awaitForm { it.error != null && !it.isBusy }
                refused.error shouldBe "This account has its own profiles. Delete them first."
                server.statuses.remove(path)
                server.bodies[path] = { json.encodeToString(Profile(UserPublic(UserId("anna"), "anna", "Anna"), true, addedTo = "User")) }
                refused.onAdd()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.addAccount == null }
            }
            json.decodeFromString<AddAccountBody>(server.changes(HttpMethod.Post).last().text()).run {
                listOf(username, password, code, pin, ownerPin) shouldBe listOf("anna", "secret", "123456", "1234", null)
            }
        }

        test("only the PIN that is needed to switch back can't be removed") {
            val anna = Profile(UserPublic(UserId("anna"), "anna", "Anna"), hasPin = true, addedTo = "User")

            fun loaded(
                current: Profile,
                vararg others: Profile,
                canOnlyWatch: Boolean = true,
            ) = ProfilesScreenModel.Loaded(listOf(current) + others, current.user.id, canOnlyWatch = canOnlyWatch)
            loaded(owner).pinReason(owner).shouldBeNull()
            loaded(owner, child).run {
                pinReason(owner).shouldNotBeNull()
                pinReason(child).shouldBeNull()
            }
            loaded(anna).run {
                canManage shouldBe false
                canEdit(anna) shouldBe true
                pinReason(anna).shouldBeNull()
            }
            loaded(anna, owner).canEdit(owner) shouldBe false
            loaded(anna, canOnlyWatch = false).pinReason(anna).shouldNotBeNull()
        }

        test("what a profile can see is described") {
            val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            val viewer = setOf(Permission.ViewCollection)
            ContentAccess(setOf(movies.id), maxAge = 0).label(viewer, listOf(movies)) shouldBe "For all ages · Movies"
            ContentAccess(emptySet()).label(viewer, listOf(movies)) shouldBe "No libraries"
            ContentAccess.All.label(viewer, listOf(movies)).shouldBeNull()
            ContentAccess(maxAge = 12).label(setOf(Permission.Global), listOf(movies)).shouldBeNull()
            ContentAccess.All.maxAgeOptions.first() shouldBe (null to "None")
            ContentAccess(maxAge = 11).maxAgeOptions shouldContain (11 to "Up to age 11")
        }
    })
