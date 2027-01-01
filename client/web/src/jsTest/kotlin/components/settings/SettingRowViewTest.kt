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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.FakeThings
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingRowViewTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var composition: Composition? = null
    private var row: SettingRow by mutableStateOf(row(SettingControl.Switch(isOn = false)))

    /** In their order, like "edit 5" or "cancel". */
    private val calls = mutableListOf<String>()

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun row(
        control: SettingControl?,
        error: String? = null,
        kind: FieldKind = FieldKind.TEXT,
        isEnabled: Boolean = true,
        default: String? = null,
        lockedBy: String? = null,
        range: String? = null,
        needsRestart: Boolean = false,
    ) = SettingRow(
        id = "wait",
        title = "Wait",
        help = "Before the next episode",
        range = range,
        control = control,
        text = null,
        isEnabled = isEnabled,
        isSaving = false,
        lockedBy = lockedBy,
        note = null,
        error = error,
        needsRestart = needsRestart,
        default = default,
        onEdit = { calls += "edit ${it.words}" },
        onSave = { calls += "save ${it.words}" },
        onCancel = { calls += "cancel" },
        onRestore = { calls += "restore" },
        onRun = { calls += "run" },
        kind = kind,
    )

    private val SettingInput.words: String
        get() = when (this) {
            is SettingInput.Values -> values.joinToString("|")
            is SettingInput.Amounts -> amounts.joinToString("|") { listOfNotNull(it.text, it.unit?.plural).joinToString(" ") }
            SettingInput.Default -> "default"
        }

    private fun check(
        control: SettingControl,
        isInForm: Boolean = false,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            row = row(control)
            composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) {
                    SettingRowView(row, isInForm, onOpen = { calls += "open" })
                    Button({ classes("other") }) { Text("Something else") }
                }
            }
            waitUntil { root.all("[data-row]").isNotEmpty() }
            block()
        }

    private suspend fun show(row: SettingRow) {
        this.row = row
        settle(50)
    }

    private fun field() = root.all("input").first() as HTMLInputElement

    private fun number(
        selected: String? = "5",
        amount: SettingAmount? = null,
    ) = SettingControl.Number(
        choices = listOf(SettingOption("0", "Off"), SettingOption("5", "5 seconds")),
        selected = selected,
        amount = amount,
        other = SettingAmount("5"),
        units = emptyList(),
        unit = "seconds",
    )

    @Test
    fun aSwitchSavesAtOnce() =
        check(SettingControl.Switch(isOn = false)) {
            root.all("label").single().click()
            assertEquals(listOf("save true"), calls)
            assertEquals("switch", field().getAttribute("role"))
            assertEquals("Wait", document.getElementById(field().getAttribute("aria-labelledby").orEmpty())?.textContent)
        }

    @Test
    fun aChoiceSavesAtOnceAndStaysWhereItWasUntilItIsSaved() =
        check(SettingControl.Choice(listOf(SettingOption("a", "Always"), SettingOption("b", "Never")), "a")) {
            val select = root.all("select").single() as HTMLSelectElement
            select.choose("b")
            assertEquals(listOf("save b"), calls)
            assertEquals("a", select.value)
        }

    @Test
    fun aTextIsSavedWithEnterOnceAndWhenItIsLeft() =
        check(SettingControl.Text("Home", example = null)) {
            field().focus()
            field().enter("Living room")
            assertFalse(field().press("Enter"))
            assertEquals(listOf("edit Living room", "save Living room"), calls)
            root.all(".other").single().takeFocus()
            settle(50)
            assertEquals(1, calls.count { it.startsWith("save") })
            calls.clear()
            field().focus()
            field().enter("Kitchen")
            root.all(".other").single().takeFocus()
            settle(50)
            assertEquals(listOf("edit Kitchen", "save Kitchen"), calls)
        }

    @Test
    fun escapeBringsTheOldTextBackAndDoesNothingElse() =
        check(SettingControl.Text("Home", example = null)) {
            field().focus()
            assertTrue(field().press("Escape"), "Without a change something else can use it")
            field().enter("Garden")
            assertFalse(field().press("Escape"))
            assertEquals(listOf("edit Garden", "cancel"), calls)
        }

    @Test
    fun aWrongValueStaysWithItsReason() =
        check(number(selected = null, amount = SettingAmount("5"))) {
            field().focus()
            field().enter("5,5")
            field().press("Enter")
            assertEquals(listOf("edit 5,5", "save 5,5"), calls)
            show(row(number(selected = null, amount = SettingAmount("5,5")), error = "Enter 0 to 10 seconds.", range = "0 to 10 seconds"))
            assertEquals("5,5", field().value)
            assertEquals("true", field().getAttribute("aria-invalid"))
            val described = field().getAttribute("aria-describedby").orEmpty().split(' ')
            assertContains(described.mapNotNull { document.getElementById(it)?.textContent }, "Enter 0 to 10 seconds.")
            calls.clear()
            root.all(".other").single().takeFocus()
            settle(50)
            assertEquals(emptyList(), calls, "It isn't thrown away")
            field().press("Enter")
            assertEquals(listOf("save 5,5"), calls)
        }

    @Test
    fun enterDoesNotReplaceWhatSomebodyElseHasSaved() =
        check(number(selected = null, amount = SettingAmount("10"))) {
            field().focus()
            field().enter("5")
            field().press("Enter")
            assertEquals(listOf("edit 5", "save 5"), calls)
            show(row(number(selected = null, amount = SettingAmount("700")), error = "Changed on another device."))
            assertEquals("700", field().value)
            calls.clear()
            field().press("Enter")
            assertEquals(emptyList(), calls)
            field().enter("6")
            field().press("Enter")
            assertEquals(listOf("edit 6", "save 6"), calls)
        }

    @Test
    fun enterDoesNotReplaceTheSameNumberWithAnotherUnit(): TestResult {
        fun hours(amount: SettingAmount) =
            SettingControl.Number(
                choices = emptyList(),
                selected = null,
                amount = amount,
                other = amount,
                units = listOf(SettingUnit.MINUTES, SettingUnit.HOURS),
                unit = null,
            )
        return check(hours(SettingAmount("2", SettingUnit.HOURS))) {
            field().focus()
            field().enter("5")
            field().press("Enter")
            assertEquals(listOf("edit 5 hours", "save 5 hours"), calls)
            show(row(hours(SettingAmount("5", SettingUnit.MINUTES)), error = "Changed on another device."))
            calls.clear()
            field().press("Enter")
            assertEquals(emptyList(), calls)
        }
    }

    @Test
    fun aNumberCanBeAnyOther() =
        check(number()) {
            val select = root.all("select").single()
            assertEquals(listOf("Off", "5 seconds", "Other\u2026"), root.all("option").map { it.textContent })
            select.focus()
            select.choose("5")
            assertEquals(listOf("edit 5", "save 5"), calls)
            calls.clear()
            select.choose("other")
            assertEquals(listOf("edit 5"), calls)
            show(row(number(selected = null, amount = SettingAmount("5"))))
            waitUntil { document.activeElement == field() }
            assertEquals<Any?>(field(), document.activeElement)
            assertEquals("decimal", field().getAttribute("inputmode"))
            assertEquals("text", field().type)
            assertContains(root.textContent.orEmpty(), "seconds")
            calls.clear()
            root.all(".other").single().takeFocus()
            settle(50)
            assertEquals(listOf("cancel"), calls, "Nothing was entered")
        }

    @Test
    fun theUnitOfADurationBelongsToItsNumber() =
        check(
            SettingControl.Number(
                choices = emptyList(),
                selected = null,
                amount = SettingAmount("90", SettingUnit.MINUTES),
                other = SettingAmount("90", SettingUnit.MINUTES),
                units = listOf(SettingUnit.MINUTES, SettingUnit.HOURS),
                unit = null,
            ),
        ) {
            field().focus()
            field().enter("2")
            root.all("select").single().takeFocus()
            root.all("select").single().choose("HOURS")
            settle(50)
            assertEquals(listOf("edit 2 minutes", "edit 2 hours"), calls, "It is saved when all of it is left")
            root.all(".other").single().takeFocus()
            settle(50)
            assertEquals("save 2 hours", calls.last())
        }

    @Test
    fun hoursAreAllDayOrBetweenTwo() =
        check(SettingControl.Hours(22 to 6, "All day")) {
            val selects = root.all("select")
            assertEquals(listOf("other", "22", "6"), selects.map { (it as HTMLSelectElement).value })
            selects[1].choose("23")
            selects[0].choose("")
            assertEquals(listOf("save 23:00-06:00", "save "), calls)
        }

    @Test
    fun aSecretIsReplacedOrRemoved() =
        check(SettingControl.Secret(isSaved = true, entered = "", isRemoved = false), isInForm = true) {
            assertEquals("password", field().type)
            assertEquals("new-password", field().getAttribute("autocomplete"))
            assertEquals("", field().value)
            field().enter("new")
            root.all("button").first { it.textContent == "Remove" }.click()
            assertEquals(listOf("edit new", "restore"), calls)
            show(row(SettingControl.Secret(isSaved = true, entered = "", isRemoved = true)))
            root.all("button").first { it.textContent == "Keep" }.click()
            assertEquals("cancel", calls.last())
        }

    @Test
    fun aPinIsOnlyEnteredAfterAPress() =
        runTest {
            row = row(SettingControl.Secret(isSaved = false, entered = "", isRemoved = false), kind = FieldKind.PIN)
            composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) { SettingRowView(row, isInForm = true, onOpen = {}) }
            }
            waitUntil { root.all("button").isNotEmpty() }
            assertContains(root.textContent.orEmpty(), "None")
            assertEquals(0, root.all("input").size)
            root.all("button").single { it.textContent == "Set PIN" }.click()
            waitUntil { root.all("input").isNotEmpty() }
            assertEquals<Any?>(field(), document.activeElement)
            assertEquals("password", field().type)
            assertEquals("numeric", field().getAttribute("inputmode"))
            field().enter("2468")
            assertEquals(listOf("edit 2468"), calls)
            root.all("button").single { it.textContent == "Cancel" }.click()
            waitUntil { root.all("input").isEmpty() }
            assertEquals("cancel", calls.last())
        }

    @Test
    fun severalAreChosenInAForm() =
        check(SettingControl.Choices(listOf(SettingOption("a", "A"), SettingOption("b", "B")), listOf("a")), isInForm = true) {
            root.all("input")[1].click()
            root.all("input")[0].click()
            assertEquals(listOf("edit a|b", "edit "), calls)
        }

    @Test
    fun entriesAreAddedAndRemoved() =
        check(
            SettingControl.Entries(
                entries = listOf(SettingAmount("a"), SettingAmount("b")),
                isNumber = false,
                units = emptyList(),
                example = null,
                none = null,
            ),
            isInForm = true,
        ) {
            root.all("[aria-label='Remove Wait, 1']").single().click()
            root.all(".as-entry-add").single().click()
            root.all("input")[1].enter("c")
            assertEquals(listOf("edit b", "edit a|b|", "edit a|c"), calls)
        }

    @Test
    fun aColorIsChosenByItsName() =
        check(SettingControl.Color(listOf(SettingOption("#3b82f6", "Blue"), SettingOption("#22c55e", "Green")), "#3b82f6")) {
            assertEquals(listOf<String?>("Blue", "Green"), root.all("input").map { it.getAttribute("aria-label") })
            root.all("input")[1].click()
            assertEquals(listOf("save #22c55e"), calls)
        }

    @Test
    fun aPlaceholderIsInsertedAtTheCursor() =
        runTest {
            row = FakeThings.rows.single { it.id == "pattern" }.withEdit()
            composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) { SettingRowView(row, isInForm = true, onOpen = {}) }
            }
            waitUntil { root.all("textarea").isNotEmpty() }
            val field = root.all("textarea").single()
            field.asDynamic().setSelectionRange(0, 0)
            root.all(".as-chip").single().click()
            assertEquals(listOf("edit {Movie Title}{Movie Title} ({Release Year})"), calls)
            assertEquals("{Movie Title}".length, field.asDynamic().selectionStart)
            assertEquals<Any?>(field, document.activeElement)
            assertContains(root.textContent.orEmpty(), "Movie (2024).mkv")
        }

    private fun SettingRow.withEdit() = row(control)

    @Test
    fun theDefaultIsRestored() =
        check(SettingControl.Switch(isOn = false)) {
            show(row(SettingControl.Switch(isOn = false), default = "On"))
            root.all("button").first { it.textContent == "Default: On" }.click()
            assertEquals(listOf("restore"), calls)
        }

    @Test
    fun whatCannotBeChangedSaysWhy() =
        check(SettingControl.Switch(isOn = false)) {
            val reason = "Set in the configuration of the server"
            show(row(SettingControl.Switch(isOn = false), isEnabled = false, lockedBy = reason, needsRestart = true))
            assertTrue(field().disabled)
            assertContains(root.textContent.orEmpty(), reason)
            assertContains(root.textContent.orEmpty(), "Applies after a restart of the server")
            show(row(SettingControl.Unsupported("Red"), isEnabled = false))
            assertContains(root.textContent.orEmpty(), "Update the app to change this")
            show(row(control = null, isEnabled = false))
            assertEquals(1, root.all(".as-setting-loading").size)
        }

    @Test
    fun everyKindOfControlIsDrawn() = checkRows(FakeThings.rows)

    @Test
    fun everythingThatASiteAsksForIsDrawn() =
        checkRows(FakeSites.rows) {
            assertContains(
                root
                    .all("[role=alert]")
                    .single()
                    .textContent
                    .orEmpty(),
                "doesn't use https",
            )
        }

    private fun checkRows(
        rows: List<SettingRow>,
        block: () -> Unit = {},
    ): TestResult =
        runTest {
            composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) {
                    rows.forEach { SettingRowView(it, isInForm = true, onOpen = {}) }
                }
            }
            waitUntil { root.all("[data-row]").size == rows.size }
            assertEquals(rows.map { it.id }, root.all("[data-row]").map { it.getAttribute("data-row") })
            // Nobody would know what such a field is for.
            val unnamed = root.all("input, select, textarea, button").filter { control ->
                val ids = control.getAttribute("aria-labelledby")?.split(' ').orEmpty()
                val names = ids.map { document.getElementById(it)?.textContent } + control.getAttribute("aria-label") + control.textContent
                val labels = control.asDynamic().labels?.length as? Int
                names.all { it.isNullOrBlank() } && (labels ?: 0) == 0
            }
            assertEquals(emptyList(), unnamed.map { it.outerHTML })
            block()
        }
}
