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
package anystream.components.settings

import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.api.SettingsConnection
import anystream.components.LocalToaster
import anystream.components.Toaster
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFeedback
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingGroupModel
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingSearchModel
import anystream.presentation.settings.pages.SettingSectionModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.things.FakeThings
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsPageViewTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var composition: Composition? = null
    private val calls = mutableListOf<String>()
    private var isAdvancedShown by mutableStateOf(false)
    private var place by mutableStateOf<String?>(null)
    private var placeCount by mutableIntStateOf(0)
    private var feedback by mutableStateOf<SettingFeedback?>(null)
    private var problem by mutableStateOf<String?>(null)
    private var slotHeight by mutableIntStateOf(20)
    private lateinit var toaster: Toaster

    private fun rows(vararg ids: String) =
        SettingGroupContent.Rows(ids.map { FakeThings.row(it, "Title of $it", SettingControl.Switch(isOn = false), "Off") })

    private fun group(
        id: String,
        title: String?,
        content: SettingGroupContent,
        scope: String? = null,
    ) = SettingGroupModel(id, title, help = null, scope = scope, content = content)

    private fun page(scopes: List<String?> = listOf(null, null)) =
        SettingPageModel(
            id = "downloads",
            title = "Downloads",
            help = null,
            icon = "downloads",
            groups = listOf(
                group("first", "Playback", rows("a", "b"), scopes[0]),
                group("clients", "Clients", SettingGroupContent.Screen("downloads.clients"), scopes[1]),
                group("sites", "Sites", SettingGroupContent.Heading),
                group("one", "First site", SettingGroupContent.Form(emptyList(), "Saved") { calls += "one" }),
                group("two", "Second site", SettingGroupContent.Form(emptyList(), "Not set") { calls += "two" }),
            ),
            advanced = listOf(group("rare", "Rarely used", rows("c", "d"))),
        )

    private var page: SettingPageModel by mutableStateOf(page())

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun model(form: SettingFormModel? = null) =
        SettingsModel(
            sections = listOf(SettingSectionModel("server", "Server", listOf(page))),
            connection = if (problem == null) SettingsConnection.READY else SettingsConnection.OFFLINE,
            problem = problem,
            search = SettingSearchModel("", {}, isChangedOnly = false, onChangedOnly = {}, results = null),
            isAdvancedShown = isAdvancedShown,
            onShowAdvanced = { isAdvancedShown = it },
            form = form,
            feedback = feedback,
            onRetry = { calls += "retry" },
        )

    private fun check(block: suspend () -> Unit): TestResult =
        runTest {
            composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) {
                    toaster = LocalToaster.current
                    SettingsPageView(page, model(), place, placeCount) { name ->
                        Div({ style { height(slotHeight.px) } }) { Text("Slot $name") }
                    }
                }
            }
            waitUntil { root.all("h1").isNotEmpty() }
            settle(50)
            block()
        }

    private val text get() = root.textContent.orEmpty()

    private fun row(id: String) = root.all("[data-row='$id']").single()

    @Test
    fun showsItsGroupsAndWhatTheClientDraws() =
        check {
            assertEquals("Downloads", root.all("h1").single().textContent)
            assertEquals(listOf<String?>("Playback", "Clients", "Sites"), root.all("h2").map { it.textContent })
            assertContains(text, "Slot downloads.clients")
            assertEquals(3, root.all(".as-settings-group").size, "The forms belong to the heading before them")
            row("two").click()
            assertEquals(listOf("two"), calls)
        }

    @Test
    fun whatIsAdvancedIsFolded() =
        check {
            val fold = root.all(".as-settings-advanced").single()
            assertEquals("Advanced (2)", fold.textContent)
            assertFalse("Title of c" in text)
            fold.click()
            waitUntil { "Title of c" in text }
            assertContains(text, "Title of c")
            assertEquals("true", fold.getAttribute("aria-expanded"))
        }

    @Test
    fun whereSettingsApplyIsOnlySaidWhenItDiffers() =
        check {
            page = page(listOf("On all your devices", "On all your devices"))
            settle(50)
            assertFalse("On all your devices" in text)
            page = page(listOf("On all your devices", "In this browser"))
            waitUntil { "In this browser" in text }
            assertContains(text, "On all your devices")
            assertContains(text, "In this browser")
        }

    @Test
    fun aPlaceIsUnfoldedAndFocused() =
        check {
            place = "d"
            waitUntil { document.activeElement == root.all("[data-row='d'] input").singleOrNull() }
            assertTrue(isAdvancedShown)
            assertEquals<Any?>(row("d").all("input").single(), document.activeElement)
            assertEquals(1, row("d").asDynamic().getAnimations().length)
            root.all("[data-row='a'] input").single().focus()
            placeCount += 1
            waitUntil { row("d").contains(document.activeElement) }
            assertTrue(row("d").contains(document.activeElement), "The same place works again")
        }

    @Test
    fun aPlaceStaysOnTheScreenWhileListsAboveItLoad() =
        check {
            fun isShown() = row("d").getBoundingClientRect().run { top >= 0 && bottom <= window.innerHeight }
            place = "d"
            waitUntil { root.all("[data-row='d']").isNotEmpty() && row("d").contains(document.activeElement) }
            slotHeight = 3000
            waitUntil { document.body!!.scrollHeight > 3000 && isShown() }
            assertTrue(isShown())
            // From now on the page belongs to the user.
            window.dispatchEvent(Event("wheel"))
            slotHeight = 9000
            settle(200)
            assertFalse(isShown())
        }

    @Test
    fun aGroupIsAPlaceToo() =
        check {
            place = "clients"
            waitUntil { document.activeElement?.getAttribute("data-group") == "clients" }
            assertEquals("clients", document.activeElement?.getAttribute("data-group"))
        }

    @Test
    fun severalChangesHaveOneUndo() =
        check {
            val shown = mutableListOf<String>()
            listOf("first", "second").forEach { name ->
                feedback = SettingFeedback("Saved", onUndo = { calls += name }, onShown = { shown += name })
                waitUntil { name in shown }
                settle(50)
            }
            val message = toaster.messages.single()
            assertEquals("Saved", message.text)
            assertEquals("Undo", message.action?.label)
            message.action?.onClick?.invoke()
            assertEquals(listOf("second", "first"), calls)
        }

    @Test
    fun aServerThatCannotBeReachedIsSaidOnce() =
        check {
            problem = "Can't reach the server."
            waitUntil { root.all(".as-error-bar").isNotEmpty() }
            assertContains(
                root
                    .all(".as-error-bar")
                    .single()
                    .textContent
                    .orEmpty(),
                "Can't reach the server.",
            )
            root.all("button").single { it.textContent == "Try again" }.click()
            assertEquals(listOf("retry"), calls)
        }
}
