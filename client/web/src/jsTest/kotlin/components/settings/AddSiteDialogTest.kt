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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.presentation.core.LastLoaded
import anystream.presentation.settings.things.AddSiteModel
import anystream.presentation.settings.things.EmptySites
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.FakeSitesPresenter
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.StepProblem
import anystream.presentation.settings.things.ThingPage
import anystream.presentation.settings.things.ThingQuestion
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.settings.things.ThingsProps
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddSiteDialogTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var composition: Composition? = null
    private val calls = mutableListOf<String>()

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        content: @Composable () -> Unit,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            composition = renderComposable(root) { FakeApp(FakeServer().client, FakeRouter()) { content() } }
            waitUntil { root.all("button").isNotEmpty() }
            settle(50)
            block()
        }

    private fun check(
        model: AddSiteModel,
        block: suspend () -> Unit,
    ): TestResult = check({ AddSiteDialog(model) }, block)

    /** The list with its dialogs, like on the page. */
    @Composable
    private fun Sites(presenter: ThingsPresenter) {
        var openId by remember { mutableStateOf<String?>(null) }
        val lastLoaded = remember { LastLoaded() }
        val props = ThingsProps(isOneForm = true, openId, onOpen = { openId = it }, onClose = { openId = null }, lastLoaded)
        val model = presenter.model(props)
        ThingList(model, onOpen = { openId = it }, isAddFirst = true)
        ThingDialog(model, onClose = { openId = null })
    }

    private val text get() = root.textContent.orEmpty()
    private val titles get() = root.all("dialog").map { it.getAttribute("aria-label") }
    private val field get() = root.all("[type=search]").single()

    private fun button(text: String) = root.all("button").last { it.textContent == text }

    private fun site(name: String) = root.all("dialog .as-thing-main").single { name in it.textContent.orEmpty() }

    @Test
    fun aSiteIsFoundAddedAndRemoved() =
        check({ Sites(remember { FakeSitesPresenter() }) }) {
            button("Add a site").click()
            waitUntil { titles == listOf<String?>("Add a site") }
            assertEquals<Any?>(field, document.activeElement)
            field.enter("twin")
            waitUntil { root.all("dialog .as-thing").size == 1 }
            site("Twin Harbor").click()
            waitUntil { titles == listOf<String?>("Add Twin Harbor") }
            assertEquals(listOf<String?>("Add Twin Harbor"), titles)
            button("Add site").click()
            waitUntil { titles.isEmpty() }
            assertEquals(1, root.all(".as-thing").size)
            waitUntil { "Twin Harbor was added" in text }
            assertContains(text, "Twin Harbor was added")
            assertFalse("No sites yet" in text)

            root.all("button.as-thing-main").single().click()
            waitUntil { titles.size == 1 }
            button("Remove site").click()
            waitUntil { titles.size == 2 }
            assertContains(text, "Downloads and the files in your libraries stay.")
            button("Remove").click()
            waitUntil { "No sites yet" in text }
            assertContains(text, "No sites yet")
        }

    @Test
    fun goingBackLeadsToTheSameSite() =
        check({ Sites(remember { FakeSitesPresenter(FakeSites.list) }) }) {
            val add = button("Add a site")
            add.focus()
            add.click()
            waitUntil { titles.size == 1 }
            field.enter("n")
            waitUntil { root.all("dialog .as-thing").size < FakeSites.items().size }
            site("Nordzb").click()
            waitUntil { titles == listOf<String?>("Add Nordzb") }
            button("Back").click()
            waitUntil { titles.size == 2 }
            // Something was entered.
            assertEquals("Discard your changes?", titles.last())
            button("Keep editing").click()
            waitUntil { titles.size == 1 }
            assertEquals(listOf<String?>("Add Nordzb"), titles)
            button("Back").click()
            waitUntil { titles.size == 2 }
            button("Discard").click()
            waitUntil { titles == listOf<String?>("Add a site") }
            settle(50)
            assertEquals("n", field.asDynamic().value as String)
            assertEquals<Any?>(site("Nordzb"), document.activeElement)
            root.all("dialog").single().press("Escape")
            waitUntil { titles.isEmpty() }
            assertEquals<Any?>(button("Add a site"), document.activeElement)
        }

    @Test
    fun sitesSayWhatTheyNeed() =
        check(FakeSites.model(FakeSites.search(FakeSites.items { calls += it }, moreText = "50 of 312 sites. Search to find more."))) {
            assertContains(site("Nordzb").textContent.orEmpty(), "2 accounts added")
            assertContains(site("Nordzb").textContent.orEmpty(), "Usenet \u00b7 Movies, shows, books \u00b7 English, German")
            assertContains(site("Nordzb").textContent.orEmpty(), "Account needed")
            assertContains(site("Amber Bay").textContent.orEmpty(), "No account")
            assertContains(text, "50 of 312 sites. Search to find more.")
            // Nothing happens with one that can't be added.
            assertEquals("DIV", site("High Wall").tagName)
            assertContains(site("High Wall").textContent.orEmpty(), "The site only lets browsers in.")
            site("Nordzb").click()
            assertEquals(listOf("nordzb"), calls)
        }

    @Test
    fun screenReadersHearWhatEachChangeHasFound(): TestResult {
        var search by mutableStateOf(FakeSites.search())
        return check({ AddSiteDialog(FakeSites.model(search)) }) {
            val status = root.all("dialog [role=status]").single()
            assertEquals<String?>("5 sites", status.textContent)
            search = FakeSites.nothing
            waitUntil { "No sites found" in status.textContent.orEmpty() }
            // It's the same element, and nothing else says it too.
            assertEquals<Any?>(status, root.all("dialog [role=status]").single())
        }
    }

    @Test
    fun aRemovalSaysWhyItTakesLong(): TestResult {
        var isBusy by mutableStateOf(false)
        return check({
            QuestionDialog(
                ThingQuestion(
                    title = "Remove Amber Bay?",
                    text = "Its settings are deleted.",
                    confirm = "Remove",
                    isBusy = isBusy,
                    busyText = "This can take long.",
                    onConfirm = { isBusy = true },
                    onDismiss = {},
                ),
            )
        }) {
            assertFalse("This can take long." in text)
            button("Remove").click()
            waitUntil { "This can take long." in text }
            assertEquals<String?>("This can take long.", root.all("dialog [role=status]").single().textContent)
        }
    }

    @Test
    fun filtersAreChosen(): TestResult {
        val search = FakeSites.search(
            filters = FakeSites.filters { id, value -> calls += "$id=$value" },
            onWithoutAccount = { calls += "account=$it" },
        )
        return check(FakeSites.model(search)) {
            root.all("[aria-label=Content]").single().choose("1")
            button("No account needed").click()
            assertEquals(listOf("content=ANIME", "account=true"), calls)
        }
    }

    @Test
    fun nothingFoundLeadsToTheOthers(): TestResult {
        val empty = EmptySites("No sites found", "No site matches the filters.", "Show 1 other site") { calls += "all" }
        return check(FakeSites.model(FakeSites.search(sites = emptyList(), text = "tongari", empty = empty))) {
            assertContains(text, "No site matches the filters.")
            button("Show 1 other site").click()
            assertEquals(listOf("all"), calls)
            // The button is about to disappear.
            assertEquals<Any?>(field, document.activeElement)
        }
    }

    @Test
    fun aFailureIsNotAnEmptyList(): TestResult {
        val search = FakeSites.search(sites = null, filters = emptyList(), failure = "There was no answer.") { calls += "retry" }
        return check(FakeSites.model(search)) {
            assertContains(text, "There was no answer.")
            assertEquals(0, root.all("select").size)
            button("Try again").click()
            assertEquals(listOf("retry"), calls)
        }
    }

    @Test
    fun sitesAreLoadedWhileTheFieldIsThere() =
        check(FakeSites.model(FakeSites.loading)) {
            assertEquals(1, root.all("[role=status][aria-label=Loading]").size)
            assertEquals<Any?>(field, document.activeElement)
        }

    @Test
    fun aSiteIsAddedInSpiteOfAFailedTest() =
        check(FakeSites.model(form = FakeSites.refusedForm.copy(onSkip = { calls += "skip" }))) {
            assertContains(text, "The site refused the username or password.")
            button("Add anyway").click()
            assertEquals(listOf("skip"), calls)
        }

    @Test
    fun aWarningIsOnlyThereOnce(): TestResult {
        val warning = "This address doesn't use https, so others on the way to the site could read what you sign in with."
        val form = FakeSites.form(problem = StepProblem("$warning Choose another.", skipText = "Add anyway"))
        return check(FakeSites.model(form = form)) {
            assertEquals(1, root.all("[role=alert]").size)
            assertContains(
                root
                    .all(".as-form-answers")
                    .single()
                    .textContent
                    .orEmpty(),
                warning,
            )
        }
    }

    @Test
    fun aSiteThatIsGoneCanOnlyBeRemoved(): TestResult {
        val page = ThingPage(
            id = "gone",
            title = "Old Lantern",
            text = null,
            icon = "site",
            warning = "Your server doesn't support this site anymore. It can only be removed.",
            actions = listOf(FakeThings.action("remove", "Remove site", isDangerous = true) { calls += "remove" }),
        )
        return check({ ThingDialog(FakeSites.list.copy(open = page), onClose = { calls += "close" }) }) {
            assertContains(text, "It can only be removed.")
            assertTrue(root.all("input, [type=submit]").isEmpty())
            button("Remove site").click()
            button("Close").click()
            assertEquals(listOf("remove", "close"), calls)
        }
    }
}
