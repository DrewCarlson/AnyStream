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
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingOption
import anystream.presentation.settings.pages.FormLine
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.FormTable
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.StepProblem
import anystream.presentation.settings.things.StepsEnd
import anystream.presentation.settings.things.ThingsModel
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FormDialogTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null
    private val calls = mutableListOf<String>()
    private val rows = listOf(
        FakeThings.row("name", "Name", SettingControl.Text("Lights", null), "Lights"),
        FakeThings.row("address", "Address", SettingControl.Text("http://home", null), "http://home"),
    )
    private var form: SettingFormModel by mutableStateOf(form())

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun form(
        hasChanges: Boolean = false,
        isBusy: Boolean = false,
        error: String? = null,
        wrongRow: String? = null,
        errorCount: Int = 0,
        testResult: SettingActionResult? = null,
        onSaveAnyway: (() -> Unit)? = null,
    ) = SettingFormModel(
        id = "lights",
        title = "Lights",
        help = "Tells other apps what happens here.",
        rows = rows.map { row ->
            val error = "It can't be reached.".takeIf { row.id == wrongRow }
            FakeThings.row(row.id, row.title, row.control, row.text, error = error)
        },
        isBusy = isBusy,
        hasChanges = hasChanges,
        error = error,
        testResult = testResult,
        onSave = { calls += "save" },
        onTest = { calls += "test" },
        onDismiss = { calls += "close" },
        errorCount = errorCount,
        onSaveAnyway = onSaveAnyway,
    )

    private fun check(
        content: @Composable () -> Unit = { FormDialog("Lights", form) },
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { content() } }
            waitUntil { root.all("dialog").isNotEmpty() }
            settle(100)
            block()
        }

    private val titles get() = root.all("dialog").map { it.getAttribute("aria-label") }

    private fun button(text: String) =
        root
            .all("dialog")
            .last()
            .all("button")
            .single { it.textContent == text }

    private fun pressOutside() {
        val dialog = root.all("dialog").last()
        listOf("mousedown", "click").forEach { dialog.dispatchEvent(MouseEvent(it, MouseEventInit(bubbles = true))) }
    }

    @Test
    fun theFirstFieldHasTheFocusAndEnterSaves() =
        check {
            val field = root.all("input").first()
            assertEquals<Any?>(field, document.activeElement)
            field.asDynamic().form.requestSubmit()
            settle(50)
            assertEquals(listOf("save"), calls)
        }

    @Test
    fun advancedRowsAreFoldedUntilOneIsWrong(): TestResult {
        val sections = listOf(FormSection("Advanced", listOf("address"), isAdvanced = true))
        form = form().copy(sections = sections)
        return check {
            assertEquals(1, root.all("input").size)
            form = form(wrongRow = "address", errorCount = 1).copy(sections = sections)
            waitUntil { root.all("input").size == 2 }
            settle(50)
            assertEquals<Any?>(root.all("input").last(), document.activeElement)
        }
    }

    @Test
    fun theFirstLineOfATableIsCopiedToTheOthers(): TestResult {
        val options = listOf(SettingOption("a", "A"), SettingOption("b", "B"))
        val copied = mutableListOf<String>()

        fun choice(
            id: String,
            value: String,
        ) = FakeThings.row(id, id, SettingControl.Choice(options, value), value, onChange = { input ->
            copied += "$id=${(input as SettingInput.Values).values.single()}"
        })
        val table = FormTable(listOf("From"), listOf(FormLine("Monday", listOf("1")), FormLine("Tuesday", listOf("2"))), "Copy to all days")
        form = form().copy(
            rows = listOf(choice("1", "b"), choice("2", "a")),
            sections = listOf(FormSection("Days", listOf("1", "2"), table = table)),
        )
        return check {
            root.all("[aria-label='Copy to all days']").single().click()
            assertEquals(listOf("2=b"), copied)
        }
    }

    @Test
    fun aFormWithoutChangesIsLeftWithoutAsking() =
        check {
            button("Cancel").click()
            root.all("dialog").single().press("Escape")
            pressOutside()
            assertEquals(listOf("close", "close", "close"), calls)
        }

    @Test
    fun changesAreOnlyLostAfterAsking() =
        check {
            form = form(hasChanges = true)
            settle(50)
            val ways = listOf<() -> Unit>(
                { button("Cancel").click() },
                { root.all("dialog").single().press("Escape") },
                { root.all("dialog").single().dispatchEvent(Event("cancel")) },
                ::pressOutside,
            )
            ways.forEach { leave ->
                leave()
                waitUntil { titles.size == 2 }
                assertEquals(listOf<String?>("Lights", "Discard your changes?"), titles)
                assertEquals("Keep editing", document.activeElement?.textContent)
                button("Keep editing").click()
                waitUntil { titles.size == 1 }
                assertEquals(emptyList(), calls)
            }
            button("Cancel").click()
            waitUntil { titles.size == 2 }
            button("Discard").click()
            settle(50)
            assertEquals(listOf("close"), calls)
        }

    @Test
    fun escapeOnlyClosesTheQuestion() =
        check {
            form = form(hasChanges = true)
            settle(50)
            button("Cancel").click()
            waitUntil { titles.size == 2 }
            root.all("dialog").last().press("Escape")
            waitUntil { titles.size == 1 }
            assertEquals(listOf<String?>("Lights"), titles)
            assertEquals(emptyList(), calls)
        }

    @Test
    fun aRefusedFormLeadsToTheWrongFieldEachTime() =
        check {
            form = form(hasChanges = true, wrongRow = "address", errorCount = 1)
            val address = root.all("input").last()
            waitUntil { document.activeElement == address }
            assertEquals<Any?>(address, document.activeElement)
            root.all("input").first().focus()
            form = form(hasChanges = true, wrongRow = "address", errorCount = 2)
            waitUntil { document.activeElement == address }
            assertEquals<Any?>(address, document.activeElement)
        }

    @Test
    fun nothingCanBeChangedWhileItIsSaved() =
        check {
            form = form(hasChanges = true, isBusy = true)
            waitUntil { root.all("fieldset:disabled").isNotEmpty() }
            assertTrue(root.all("input").all { it.asDynamic().matches(":disabled") as Boolean })
            assertTrue(button("Saving\u2026").hasAttribute("disabled"))
            button("Cancel").click()
            assertEquals(listOf("close"), calls)
        }

    @Test
    fun aRunningTestDoesNotLoseChanges() =
        check {
            form = form(hasChanges = true)
            settle(50)
            button("Test").click()
            form = form(hasChanges = true, isBusy = true)
            waitUntil { root.all("button").any { it.textContent == "Testing\u2026" } }
            listOf<() -> Unit>({ button("Cancel").click() }, { root.all("dialog").single().press("Escape") }).forEach { leave ->
                leave()
                waitUntil { titles.size == 2 }
                assertEquals(listOf<String?>("Lights", "Discard your changes?"), titles)
                button("Keep editing").click()
                waitUntil { titles.size == 1 }
            }
            assertEquals(listOf("test"), calls)

            // Saving afterwards isn't taken for a test.
            form = form(hasChanges = true)
            settle(50)
            root
                .all("input")
                .first()
                .asDynamic()
                .form
                .requestSubmit()
            form = form(hasChanges = true, isBusy = true)
            waitUntil { root.all("button").any { it.textContent == "Saving\u2026" } }
            button("Cancel").click()
            assertEquals(listOf("test", "save", "close"), calls)
        }

    @Test
    fun theMenuOfABusyFormDoesNothing(): TestResult {
        val actions = listOf("one", "two", "three").map { id -> FakeThings.action(id, id) { calls += id } }
        form = form(isBusy = true)
        return check({ FormDialog("Lights", form, actions = actions) }) {
            suspend fun openMenu(): List<HTMLElement> {
                root.all("dialog [aria-label=More]").single().click()
                waitUntil { root.all("[role=menuitem]").size == 3 }
                return root.all("[role=menuitem]")
            }
            val items = openMenu()
            assertEquals(listOf(true, true, true), items.map { it.hasAttribute("disabled") })
            items.forEach { it.click() }
            assertEquals(emptyList(), calls)
            root.all("dialog [aria-label=More]").single().click()
            waitUntil { root.all("[role=menuitem]").isEmpty() }

            form = form()
            settle(50)
            openMenu().first().click()
            assertEquals(listOf("one"), calls)
        }
    }

    @Test
    fun theTestSaysWhatItFound() =
        check {
            button("Test").click()
            assertEquals(listOf("test"), calls)
            form = form(testResult = SettingActionResult(true, "Answered after 0.2 seconds"))
            waitUntil { root.all(".as-form-answer").isNotEmpty() }
            assertContains(
                root
                    .all(".as-form-answer.is-good")
                    .single()
                    .textContent
                    .orEmpty(),
                "Answered after 0.2 seconds",
            )
            // Wherever the fields are scrolled to.
            assertEquals(0, root.all(".as-form-body .as-form-answer").size)
        }

    @Test
    fun anObjectionCanBeIgnored() =
        check {
            form = form(hasChanges = true, error = "There was no answer.", onSaveAnyway = { calls += "anyway" })
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            assertContains(
                root
                    .all("[role=alert]")
                    .single()
                    .textContent
                    .orEmpty(),
                "There was no answer.",
            )
            assertEquals(0, root.all(".as-form-body [role=alert]").size)
            button("Save anyway").click()
            assertEquals(listOf("anyway"), calls)
        }

    @Test
    fun aThingHasItsActionsBesideTheForm() =
        check({
            val delete = FakeThings.action("delete", "Delete webhook", isDangerous = true) { calls += "delete" }
            val page = FakeThings.page.copy(groups = emptyList(), advanced = emptyList(), form = form, actions = listOf(delete))
            ThingDialog(FakeThings.list.copy(open = page), onClose = {})
        }) {
            assertContains(root.textContent.orEmpty(), "The last message didn't arrive.")
            button("Delete webhook").click()
            assertEquals(listOf("delete"), calls)
        }

    @Test
    fun aQuestionIsInFrontAndItsHarmlessButtonHasTheFocus() =
        check({
            val page = FakeThings.page.copy(groups = emptyList(), advanced = emptyList(), form = form, question = FakeThings.question)
            ThingDialog(FakeThings.list.copy(open = page), onClose = {})
        }) {
            assertEquals(listOf<String?>("Lights", "Delete Lights?"), titles)
            assertEquals("Cancel", document.activeElement?.textContent)
        }

    @Test
    fun aQuestionOfTheListHasNoPageBehindIt() =
        check({
            val page = FakeThings.page.copy(
                text = null,
                warning = null,
                groups = emptyList(),
                advanced = emptyList(),
                actions = emptyList(),
                question = FakeThings.question,
            )
            ThingDialog(FakeThings.list.copy(open = page), onClose = {})
        }) {
            assertEquals(listOf<String?>("Delete Lights?"), titles)
        }

    @Test
    fun aThingWithoutAFormShowsItsRows() =
        check({ ThingDialog(FakeThings.list.copy(open = FakeThings.page), onClose = { calls += "left" }) }) {
            assertContains(root.textContent.orEmpty(), "/media/movies")
            assertEquals(1, root.all("button").count { it.textContent == "Delete webhook" }, "It is a row already")
            button("Close").click()
            assertEquals(listOf("left"), calls)
        }

    @Test
    fun aNewThingCanBeAddedInSpiteOfAProblem() =
        check({
            val steps = FakeThings.steps.copy(
                index = 0,
                count = 1,
                form = form,
                mainText = "Add webhook",
                problem = StepProblem("There was no answer.", skipText = "Add anyway"),
                onSkip = { calls += "skip" },
            )
            ThingDialog(FakeThings.list.copy(steps = steps), onClose = {})
        }) {
            assertEquals(listOf<String?>("Add webhook"), titles)
            button("Add webhook").click()
            button("Add anyway").click()
            assertEquals(listOf("save", "skip"), calls)
        }

    @Test
    fun nothingClosesWhileASecretIsMade() =
        check({
            val steps = FakeThings.steps.copy(index = 0, count = 1, form = form, canClose = false, onClose = { calls += "close" })
            ThingDialog(FakeThings.list.copy(steps = steps), onClose = {})
        }) {
            form = form(hasChanges = true, isBusy = true)
            settle(50)
            assertTrue(button("Cancel").hasAttribute("disabled"))
            root.all("dialog").single().press("Escape")
            pressOutside()
            settle(50)
            assertEquals(1, titles.size)
            assertEquals(emptyList(), calls)
        }

    @Test
    fun aSecretIsNotLostByAccident() =
        check({ ThingDialog(FakeThings.list.withSecret(), onClose = {}) }) {
            assertEquals("0123456789abcdef0123456789abcdef", (root.all("input").first() as HTMLInputElement).value)
            root.all("dialog").single().press("Escape")
            waitUntil { titles.size == 2 }
            assertEquals("Have you copied it?", titles.last())
            assertFalse("done" in calls)
            button("Go back").click()
            waitUntil { titles.size == 1 }
            button("Done").click()
            assertEquals(listOf("done"), calls)
        }

    private fun ThingsModel.withSecret(): ThingsModel {
        val end = checkNotNull(FakeThings.lastStep.end)
        val shown = StepsEnd(end.title, end.text, end.secret, end.link, end.hasQr) { calls += "done" }
        return copy(steps = FakeThings.lastStep.copy(end = shown))
    }
}
