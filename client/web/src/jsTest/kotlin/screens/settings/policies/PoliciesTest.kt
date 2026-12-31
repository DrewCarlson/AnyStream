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
package anystream.screens.settings.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import anystream.FakeApp
import anystream.FakeServer
import anystream.PathRouter
import anystream.all
import anystream.client.api.SettingsConnection
import anystream.client.json
import anystream.components.LocalMobileNavigation
import anystream.components.MobileNavigationState
import anystream.models.Permission
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAnswer
import anystream.models.api.PolicyEffect
import anystream.models.api.PolicyQuestion
import anystream.models.api.PolicySetup
import anystream.models.api.PolicySetupBody
import anystream.models.api.PolicySetupResult
import anystream.models.api.SavePolicyBody
import anystream.presentation.policies.FakePolicies
import anystream.presentation.policies.PolicyEditorPresenter
import anystream.presentation.policies.PolicyListPresenter
import anystream.presentation.policies.PolicyPresenters
import anystream.presentation.policies.PolicySetupPresenter
import anystream.presentation.policies.SeasonGroupPresenter
import anystream.presentation.policies.TitlePolicyPresenter
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingGroupModel
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingSearchModel
import anystream.presentation.settings.pages.SettingSectionModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsModel
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.settings.things.ThingsProps
import anystream.screens.settings.GuardedRouter
import anystream.screens.settings.LastPlace
import anystream.screens.settings.LocalSettings
import anystream.screens.settings.LocalUnsavedChanges
import anystream.screens.settings.SettingsScreen
import anystream.screens.settings.UnsavedChanges
import anystream.screens.settings.UnsavedChangesDialog
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val API = "/api/policies"
private const val DOWNLOADS = "/settings/downloads"
private const val POLICIES = "$DOWNLOADS/policies"

class PoliciesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val pages = PathRouter(POLICIES)
    private val changes = UnsavedChanges()
    private var composition: Composition? = null

    private val qualities = object : ThingsPresenter {
        @Composable
        override fun model(props: ThingsProps): ThingsModel =
            FakeThings.list.copy(open = FakeThings.page.takeIf { props.openId == "hd" }, banner = null, feedback = null)
    }

    @BeforeTest
    fun answer() {
        LastPlace.clear()
        server.session.writePermissions(setOf(Permission.ConfigureSystem))
        server.bodies[API] = json.encodeToString(FakePolicies.response)
        server.results["$API/preview"] = json.encodeToString(FakePolicies.preview)
    }

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        localStorage.clear()
    }

    private val settings: SettingsModel
        get() {
            val groups = listOf(SettingGroupModel("quality", "Policies", null, null, SettingGroupContent.Screen("downloads.quality")))
            val page = SettingPageModel("downloads", "Downloads", help = null, icon = "downloads", groups = groups, advanced = emptyList())
            return SettingsModel(
                sections = listOf(SettingSectionModel("server", "Server", listOf(page))),
                connection = SettingsConnection.READY,
                problem = null,
                search = SettingSearchModel("", {}, isChangedOnly = false, onChangedOnly = {}, results = null),
                isAdvancedShown = false,
                onShowAdvanced = {},
                form = null,
                feedback = null,
                onRetry = {},
            )
        }

    private suspend fun open(address: String) {
        pages.navigate(address)
        pages.opened.clear()
        val client = server.client
        val presenters = PolicyPresenters(
            list = PolicyListPresenter(client),
            editor = PolicyEditorPresenter(client),
            setup = PolicySetupPresenter(client),
            title = TitlePolicyPresenter(client),
            seasonGroup = SeasonGroupPresenter(client),
        )
        val router = GuardedRouter(pages, changes)
        val navigation = MobileNavigationState().apply { mobile = false }
        composition = renderComposable(root) {
            CompositionLocalProvider(
                LocalSettings provides settings,
                LocalMobileNavigation provides navigation,
                LocalUnsavedChanges provides changes,
            ) {
                FakeApp(client, router) {
                    SettingsScreen(mapOf(ThingKind.QUALITY to qualities), presenters)
                    UnsavedChangesDialog(changes)
                }
            }
        }
        waitUntil { root.all("[aria-label=Loading]").isEmpty() }
        settle()
    }

    private fun text() = root.textContent.orEmpty()

    private val heading get() = root.all("h1").map { it.textContent }.singleOrNull()

    private fun buttons(name: String) =
        root.all("button").filter { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private fun button(name: String) = buttons(name).single()

    private fun item(name: String) = root.all("[data-policy-item]").single { it.querySelector(".as-setting-label")?.textContent == name }

    private suspend fun enter(
        field: HTMLElement,
        value: String,
        event: String = "input",
    ) {
        field.asDynamic().value = value
        field.dispatchEvent(Event(event, EventInit(bubbles = true)))
        settle(50)
    }

    private fun choices() = root.all(".as-policy-choices .as-setting-label").map { it.textContent }

    @Test
    fun theDownloadsLeadToThePolicies() =
        runTest {
            open(DOWNLOADS)
            assertFalse("Lights" in text())
            root.all("a.as-setting-row").single().click()
            waitUntil { heading == "Policies" }
            assertEquals(POLICIES, pages.path)
        }

    @Test
    fun olderServersKeepTheirQualities() =
        runTest {
            server.bodies -= API
            server.unknown = setOf(API)
            open(POLICIES)
            assertEquals(DOWNLOADS, pages.path)
            waitUntil { "Lights" in text() }
            assertContains(text(), "Lights")
            pages.navigate("$DOWNLOADS/quality/hd")
            waitUntil { root.all("dialog").isNotEmpty() }
            assertEquals(1, root.all("dialog").size)
        }

    @Test
    fun anOldAddressOfAQualityOpensItsPolicy() =
        runTest {
            open("$DOWNLOADS/quality/shows")
            waitUntil { heading == "Shows" }
            assertEquals("$POLICIES/shows", pages.path)
        }

    @Test
    fun showsAndMoviesCanHaveASecondVersion() =
        runTest {
            open(POLICIES)
            val selects = root.all("select").map { it as HTMLSelectElement }
            assertEquals(
                listOf("Movies", "Shows", "Anime", "Second version of movies", "Second version of shows"),
                selects.map { select -> root.querySelector("#${select.getAttribute("aria-labelledby")}")?.textContent },
            )
            assertEquals(listOf("movies", "shows", "shows", "", ""), selects.map { it.value })
            assertEquals("$POLICIES/shows", root.all(".as-thing a")[1].getAttribute("href"))
            enter(selects.last(), "4k", "change")
            waitUntil { "PUT $API/assignments" in server.requests }
            assertContains(server.changes.last(), "SECOND_SHOWS")
            assertContains(server.changes.last(), "\"4k\"")
        }

    @Test
    fun anUseThatIsNotSavedKeepsItsPolicy() =
        runTest {
            server.refused = setOf("$API/assignments")
            open(POLICIES)
            enter(root.all("select").first(), "4k", "change")
            waitUntil { root.all(".as-setting-problem").isNotEmpty() }
            assertEquals("Couldn't change the policy. Try again.", root.all(".as-setting-problem").single().textContent)
            assertEquals("movies", (root.all("select").first() as HTMLSelectElement).value)
        }

    @Test
    fun aPolicyThatIsNotSavedStaysOpen() =
        runTest {
            open("$POLICIES/shows")
            root.all("[aria-label='Importance of Language'] button").first().click()
            waitUntil { !button("Save").hasAttribute("disabled") }
            server.refused = setOf("$API/shows")
            button("Save").click()
            waitUntil { "Couldn't save the policy" in text() }
            assertEquals("$POLICIES/shows", pages.path)
            assertFalse(button("Save").hasAttribute("disabled"))
            assertFalse("POST $API/shows/effect" in server.requests)
        }

    @Test
    fun aPreviewThatFailedIsTriedAgain() =
        runTest {
            server.refused = setOf("$API/preview")
            open("$POLICIES/shows")
            waitUntil { "Couldn't try the policy." in text() }
            // The policy itself can still be changed.
            assertEquals("Shows", heading)
            server.refused = emptySet()
            button("Try again").click()
            waitUntil { "FOX wins over LYNX" in text() }
            assertFalse("Couldn't try the policy." in text())
        }

    @Test
    fun aPolicyIsNotOpenToThoseWhoCannotChangeIt() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            open("$POLICIES/shows")
            assertEquals("Policy", heading)
            assertTrue(root.all("[data-policy-item]").isEmpty())
        }

    @Test
    fun withoutPermissionNothingCanBeChanged() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            open(POLICIES)
            assertTrue(root.all("select, .as-btn-primary, .as-thing a").isEmpty())
            assertContains(text(), "38 titles")
        }

    @Test
    fun aPolicyIsChangedAndSaved() =
        runTest {
            open("$POLICIES/shows")
            assertEquals("Shows", heading)
            assertContains(text(), "FOX wins over LYNX")
            assertTrue(button("Save").hasAttribute("disabled"))
            item("Video codec").click()
            waitUntil { choices().isNotEmpty() }
            assertEquals(listOf<String?>("AV1", "HEVC", "H.264"), choices())

            // It moves, but the focus stays on its button.
            button("Move H.264 up").focus()
            button("Move H.264 up").click()
            waitUntil { choices() == listOf<String?>("AV1", "H.264", "HEVC") }
            settle()
            assertEquals<Any?>(button("Move H.264 up"), document.activeElement)
            assertContains(text(), "H.264 is now number 2")
            button("Never HEVC").click()
            waitUntil { button("Never HEVC").getAttribute("aria-pressed") == "true" }
            val importance = root.all("[aria-label='Importance of Video codec'] button")
            importance.single { it.textContent == "High" }.click()
            waitUntil { importance.any { it.getAttribute("aria-pressed") == "true" && it.textContent == "High" } }
            enter(root.all("input[type=number]").single(), "40", "change")
            assertEquals(
                "20",
                root
                    .all("input[type=number]")
                    .single()
                    .asDynamic()
                    .value as String,
            )

            waitUntil { "20 points is the most" in text() }
            server.results["$API/shows"] = ""
            server.results["$API/shows/effect"] = json.encodeToString(PolicyEffect(12, 5_000_000_000, listOf("Winter Bakery")))
            button("Save").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            val body = json.decodeFromString<SavePolicyBody>(server.changes[server.changes.lastIndex - 1])
            val codec = body.policy.items.single { it.type == "codec" }
            assertEquals(20, codec.points)
            assertEquals(listOf("av1" to false, "h264" to false, "hevc" to true), codec.choices.map { it.value to it.isNever })
            // Nobody has seen it, but it's still there.
            assertTrue(body.policy.items.any { it.type == "hologram" })

            assertContains(
                root
                    .all("dialog")
                    .single()
                    .textContent
                    .orEmpty(),
                "Winter Bakery",
            )
            button("Keep my files").click()
            waitUntil { heading == "Policies" }
            assertEquals(POLICIES, pages.path)
            assertFalse("POST $API/shows/replace" in server.requests)
            assertContains(text(), "Shows was saved")
        }

    @Test
    fun filesAreOnlyReplacedWhenThePersonWantsIt() =
        runTest {
            open("$POLICIES/shows")
            root.all("[aria-label='Importance of Language'] button").first().click()
            waitUntil { !button("Save").hasAttribute("disabled") }
            server.results["$API/shows"] = ""
            server.results["$API/shows/effect"] = json.encodeToString(PolicyEffect(1, 5_000))
            server.results["$API/shows/replace"] = ""
            button("Save").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            button("Replace 1 file").click()
            waitUntil { "POST $API/shows/replace" in server.requests }
            waitUntil { pages.path == POLICIES }
            assertEquals(POLICIES, pages.path)
        }

    @Test
    fun anAddedItemIsOpenAndHasTheFocus() =
        runTest {
            open("$POLICIES/movies")
            button("Add another item").click()
            waitUntil { root.all("dialog .as-option").isNotEmpty() }
            // Only shows have a group from before.
            assertFalse(root.all("dialog .as-option").any { "Same group" in it.textContent.orEmpty() })
            root.all("dialog .as-option").single { "Preferred groups" in it.textContent.orEmpty() }.click()
            waitUntil { root.all("dialog").isEmpty() }
            settle()
            assertEquals("true", item("Preferred groups").getAttribute("aria-expanded"))
            assertEquals<Any?>(item("Preferred groups"), document.activeElement)

            enter(root.all("[aria-label=Group]").single(), "FOX")
            button("Add").click()
            waitUntil { choices() == listOf<String?>("FOX") }
            assertEquals(listOf<String?>("FOX"), choices())
            assertEquals(
                "",
                root
                    .all("[aria-label=Group]")
                    .single()
                    .asDynamic()
                    .value as String,
            )
        }

    @Test
    fun aLanguageIsFoundByTyping() =
        runTest {
            open("$POLICIES/shows")
            item("Language").click()
            waitUntil { buttons("Add a choice").isNotEmpty() }
            button("Add a choice").click()
            waitUntil { root.all("dialog input[type=search]").isNotEmpty() }
            assertEquals(50, root.all("dialog .as-option").size)
            enter(root.all("dialog input[type=search]").single(), "original and german")
            root.all("dialog .as-option").single().click()
            waitUntil { choices().size == 3 }
            assertEquals("Original and German", choices().last())
        }

    @Test
    fun changesAreNotLostWithoutAQuestion() =
        runTest {
            open("$POLICIES/shows")
            enter(root.all("[aria-labelledby='policy-time-wait']").single(), "15")
            root.all(".as-back-link").single().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertEquals("$POLICIES/shows", pages.path)
            button("Discard").click()
            waitUntil { heading == "Policies" }
            assertEquals(POLICIES, pages.path)
        }

    @Test
    fun aNewPolicyNeedsAName() =
        runTest {
            open("$POLICIES/new")
            assertEquals("New policy", heading)
            button("Save").click()
            waitUntil { root.all("#policy-name-error").isNotEmpty() }
            assertContains(text(), "Check the marked fields.")
            server.results[API] = ""
            enter(root.all(".as-policy-start input").single(), "Kids")
            button("Save").click()
            waitUntil { "POST $API" in server.requests }
            assertContains(server.changes.last { "\"name\"" in it }, "Kids")
            waitUntil { pages.path == POLICIES }
            assertEquals(POLICIES, pages.path)
        }

    @Test
    fun onlyUnusedPoliciesCanBeDeleted() =
        runTest {
            open("$POLICIES/shows")
            assertTrue(button("Delete policy").hasAttribute("disabled"))
            assertContains(text(), "Choose another policy for its titles first.")
            pages.navigate("$POLICIES/4k")
            waitUntil { heading == "4K" }
            server.results["$API/4k"] = ""
            button("Delete policy").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            button("Delete").click()
            waitUntil { "DELETE $API/4k" in server.requests }
            assertContains(server.requests, "DELETE $API/4k")
        }

    private fun answerQuestions() {
        fun question(
            id: String,
            title: String,
            vararg answers: String,
        ) = PolicyQuestion(
            id,
            title,
            "Text",
            answers.mapIndexed { index, name ->
                PolicyAnswer(
                    name,
                    name,
                    "About",
                    "$name it is.",
                    index == 1,
                )
            },
        )
        val questions = listOf(question("picture", "How sharp?", "720p", "1080p", "Both"), question("size", "How large?", "Small", "Large"))
        server.bodies["$API/setup"] = json.encodeToString(PolicySetup(questions))
        server.results["$API/setup/preview"] = json.encodeToString(PolicySetupResult(listOf(FakePolicies.preview)))
        server.results["$API/setup"] = ""
    }

    @Test
    fun questionsFillInThePolicies() =
        runTest {
            answerQuestions()
            open("$POLICIES/setup")
            assertEquals("How sharp?", heading)
            assertContains(text(), "Question 1 of 2")
            assertEquals(
                "50%",
                root
                    .all(".as-policy-progress > div")
                    .single()
                    .style.width,
            )
            val answers = root.all("input[type=radio]")
            assertEquals(listOf(false, true, false), answers.map { it.asDynamic().checked as Boolean })
            answers.first().click()
            waitUntil {
                root
                    .all(".as-option.is-selected")
                    .singleOrNull()
                    ?.textContent
                    ?.startsWith("720p") == true
            }
            button("Next").click()
            waitUntil { heading == "How large?" }
            button("Show the result").click()
            waitUntil { "Winter Bakery" in text() }
            assertEquals(listOf<String?>("720p it is.", "Large it is."), root.all(".as-policy-summary li").map { it.textContent })
            assertFalse("POST $API/setup" in server.requests)
            button("Save and start").click()
            waitUntil { "POST $API/setup" in server.requests }
            val body = json.decodeFromString<PolicySetupBody>(server.changes.last())
            assertEquals(mapOf("picture" to "720p", "size" to "Large"), body.answers)
            waitUntil { pages.path == POLICIES }
            assertEquals(POLICIES, pages.path)
        }

    @Test
    fun theAnswersAreNotLostWithoutAQuestion() =
        runTest {
            answerQuestions()
            open("$POLICIES/setup")
            root.all("input[type=radio]").first().click()
            waitUntil {
                root
                    .all(".as-option.is-selected")
                    .singleOrNull()
                    ?.textContent
                    ?.startsWith("720p") == true
            }
            GuardedRouter(pages, changes).navigate(DOWNLOADS)
            waitUntil { root.all("dialog").isNotEmpty() }
            assertEquals("$POLICIES/setup", pages.path)
            button("Discard").click()
            waitUntil { pages.path == DOWNLOADS }
        }

    @Test
    fun theQuestionsCanBeSkipped() =
        runTest {
            answerQuestions()
            server.bodies[API] = json.encodeToString(PoliciesResponse(FakePolicies.response.policies, items = FakePolicies.items))
            open(DOWNLOADS)
            root.all("a.as-setting-row").single { "Set up with questions" in it.textContent.orEmpty() }.click()
            waitUntil { heading == "How sharp?" }
            button("Skip for now").click()
            waitUntil { heading == "Policies" }
            assertTrue(server.changes.isEmpty())
        }
}
