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
package anystream.ui.settings.pages

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import anystream.client.api.SettingsConnection
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.app.SettingsPlace
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingGroupModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsModel
import anystream.routing.Routes
import anystream.ui.ScreenFixture
import anystream.ui.util.LocalBottomSpace
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

private fun serverPage(
    vararg groups: SettingGroupModel,
    advanced: List<SettingGroupModel> = emptyList(),
) = settings(server = listOf(page("downloads", "Downloads", *groups, advanced = advanced)))

private fun open(
    settings: SettingsModel,
    page: String = "downloads",
    model: SettingsPageScreenModel = SettingsPageScreenModel(page),
    slots: SettingsSlots = SettingsSlots(),
    isTelevision: Boolean = false,
    onOpen: (Routes) -> Unit = {},
): ScreenFixture =
    if (isTelevision) {
        television { SettingsPageScreen(model, settings, onOpen, onBackClick = null, slots = slots) }
    } else {
        phone { SettingsPageScreen(model, settings, onOpen, onBackClick = {}, slots = slots) }
    }

private fun SettingInput?.values() = (this as? SettingInput.Values)?.values

/** A text that is saved as the editor of the settings does it. The first try with an empty one fails. */
private class SavedText {
    val draft = Changing<String?>(null)
    val error = Changing<String?>(null)
    val saved = Changing("Living room")
    val isSaving = Changing(false)

    fun row(): SettingRow {
        val fake = FakeThings.row("name", "Name", SettingControl.Text(draft.value ?: saved.value, null), saved.value)
        return SettingRow(
            id = fake.id,
            title = fake.title,
            help = null,
            range = null,
            control = fake.control,
            text = fake.text,
            isEnabled = true,
            isSaving = isSaving.value,
            lockedBy = null,
            note = null,
            error = error.value,
            needsRestart = false,
            default = null,
            onEdit = {
                draft.value = it.values()?.single()
                error.value = null
            },
            onSave = {
                val text = it.values()?.single().orEmpty()
                if (text.isEmpty()) {
                    error.value = "This can't be empty."
                } else {
                    saved.value = text
                    draft.value = null
                }
            },
            onCancel = {
                draft.value = null
                error.value = null
            },
            onRestore = {},
            onRun = {},
        )
    }
}

class SettingsPageScreenTest :
    FunSpec({
        test("a switch saves at once") {
            var saved: SettingInput? = null
            val row = FakeThings.row("on", "Automatic", SettingControl.Switch(isOn = true), "On") { saved = it }
            open(serverPage(rowGroup("general", row))).use { screen ->
                screen.names shouldContainInOrder listOf("Downloads", "general", "Automatic")
                screen.click("Automatic")
            }
            saved.values() shouldBe listOf("false")
        }

        test("a single choice is saved when it is pressed") {
            var saved: SettingInput? = null
            val choice = FakeThings.rows.first { it.id == "choice" }
            val row = FakeThings.row("choice", "Choice", choice.control, "Simple") { saved = it }
            open(serverPage(rowGroup("general", row))).use { screen ->
                screen.textsOf("Choice") shouldBe listOf("Choice", "Simple")
                screen.click("Choice")
                screen.click("With quality")
                screen.names shouldNotContain "With quality"
            }
            saved.values() shouldBe listOf("quality")
        }

        test("a text is saved with the button, and what is wrong keeps the form open") {
            val text = SavedText()
            val model = SettingsPageScreenModel("downloads")
            phone {
                SettingsPageScreen(model, serverPage(rowGroup("general", text.row())), {}, onBackClick = {}, slots = SettingsSlots())
            }.use { screen ->
                screen.click("Name")
                screen.enterText("")
                screen.click("Save")
                screen.names shouldContain "This can't be empty."
                screen.names shouldContain "Save"
                text.saved.value shouldBe "Living room"

                screen.enterText("Kitchen")
                screen.click("Save")
                screen.names shouldNotContain "Save"
                screen.textsOf("Name") shouldBe listOf("Name", "Kitchen")
            }
        }

        test("closing without saving forgets what was typed after a question") {
            val text = SavedText()
            val model = SettingsPageScreenModel("downloads")
            phone {
                SettingsPageScreen(model, serverPage(rowGroup("general", text.row())), {}, onBackClick = {}, slots = SettingsSlots())
            }.use { screen ->
                screen.click("Name")
                screen.enterText("Kitchen")
                screen.click("Close")
                screen.names shouldContain "Discard your changes?"
                screen.click("Discard")
                screen.names shouldNotContain "Save"
                text.draft.value shouldBe null
                screen.textsOf("Name") shouldBe listOf("Name", "Living room")
            }
        }

        test("the focus of a remote control returns to the row") {
            val rows = arrayOf(
                FakeThings.row("first", "First", SettingControl.Switch(isOn = true), "On"),
                FakeThings.rows.first { it.id == "choice" },
            )
            open(serverPage(rowGroup("general", *rows)), isTelevision = true).use { screen ->
                screen.focused shouldBe "First"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Choice"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Simple"
                screen.goBack()
                screen.focused shouldBe "Choice"
            }
        }

        test("a setting keeps the focus while it is saved") {
            val text = SavedText()
            val choice = FakeThings.rows.first { it.id == "choice" }
            television {
                val settings = serverPage(rowGroup("general", text.row(), choice))
                SettingsPageScreen(SettingsPageScreenModel("downloads"), settings, {}, onBackClick = null, slots = SettingsSlots())
            }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Choice"
                text.isSaving.value = true
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Choice"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Name"
                text.isSaving.value = false
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Name"
            }
        }

        test("what can't be changed says why") {
            val rows = listOf("locked", "later").map { id -> FakeThings.rows.first { it.id == id } }.toTypedArray()
            open(serverPage(rowGroup("general", *rows))).use { screen ->
                screen.textsOf("Locked") shouldContain "Turned off in the configuration of the server."
                (SemanticsProperties.Disabled in screen.node("Locked").config) shouldBe true
                screen.names shouldContainInOrder listOf("Later", "Red", "Update the app to change this")
            }
        }

        test("a value that isn't known isn't shown as another one") {
            val row = FakeThings.rows.first { it.id == "unknown" }
            open(serverPage(rowGroup("general", row))).use { screen ->
                screen.names shouldContain "Not loaded"
                screen.nodes.none { it.config.getOrNull(SemanticsProperties.ToggleableState) != null } shouldBe true
            }
        }

        test("a link unfolds the advanced settings and is only followed once") {
            val isShown = Changing(false)
            val place = Changing<SettingsPlace?>(null)
            var shown = 0
            place.value = SettingsPlace("later") {
                shown++
                place.value = null
            }
            val advanced = rowGroup("more", FakeThings.row("later", "Hidden", SettingControl.Switch(isOn = true), "On"))
            val server = listOf(page("downloads", "Downloads", rowGroup("general"), advanced = listOf(advanced)))
            phone {
                SettingsPageScreen(
                    model = SettingsPageScreenModel("downloads"),
                    settings = settings(server = server, isAdvancedShown = isShown.value, onShowAdvanced = { isShown.value = it }),
                    onOpen = {},
                    onBackClick = {},
                    place = place.value,
                    slots = SettingsSlots(),
                )
            }.use { screen ->
                screen.names shouldContainInOrder listOf("Advanced (1)", "Hidden")
                screen.click("Advanced (1)")
                screen.names shouldNotContain "Hidden"
            }
            shown shouldBe 1
        }

        test("a setting that a link leads to isn't hidden behind the bar at the bottom") {
            val place = Changing<SettingsPlace?>(null)
            place.value = SettingsPlace("row 15") { place.value = null }
            val rows = List(20) { FakeThings.row("row $it", "Row $it", SettingControl.Switch(isOn = true), "On") }.toTypedArray()
            phone(height = 600) {
                CompositionLocalProvider(LocalBottomSpace provides 140.dp) {
                    SettingsPageScreen(
                        model = SettingsPageScreenModel("downloads"),
                        settings = serverPage(rowGroup("general", *rows)),
                        onOpen = {},
                        onBackClick = {},
                        place = place.value,
                        slots = SettingsSlots(),
                    )
                }
            }.use { screen ->
                val row = screen.boundsOf("Row 15")
                (row.height > 0 && row.bottom <= 600 - 140) shouldBe true
            }
        }

        test("forms below a title are rows that open them") {
            val opened = mutableListOf<String>()

            fun form(name: String) =
                SettingGroupModel(name, name, null, null, SettingGroupContent.Form(listOf("$name.key"), "Not set") { opened += name })
            val heading = SettingGroupModel("services", "Services", null, null, SettingGroupContent.Heading)
            open(serverPage(heading, form("Last.fm"), form("Trakt"))).use { screen ->
                screen.names.count { it == "Last.fm" } shouldBe 1
                screen.names shouldContainInOrder listOf("Services", "Last.fm", "Trakt")
                screen.click("Trakt")
            }
            opened shouldBe listOf("Trakt")
        }

        test("the open form of the page is shown") {
            var closed = 0
            val form = FakeThings.form("Last.fm", listOf(FakeThings.rows.first { it.id == "name" }), onDismiss = { closed++ })
            val group = SettingGroupModel(form.id, "Last.fm", null, null, SettingGroupContent.Form(listOf("name"), "Saved") {})
            open(settings(server = listOf(page("downloads", "Downloads", group)), form = form)).use { screen ->
                screen.names shouldContain "Save"
                screen.click("Close")
                screen.click("Discard")
            }
            closed shouldBe 1
        }

        test("things that the user can't see have no title") {
            val groups = arrayOf(screenGroup("downloads.clients", "Clients"), screenGroup("downloads.names", "File names"))
            val things = mapOf(
                ThingKind.DOWNLOAD_CLIENT to FakeThings.list,
                ThingKind.FILE_NAMES to FakeThings.list.copy(isForbidden = true),
            )
            open(serverPage(*groups), model = SettingsPageScreenModel("downloads", things)).use { screen ->
                screen.names shouldContainInOrder listOf("Clients", "Lights")
                screen.names shouldNotContain "File names"
            }
        }

        test("automatic downloads come first until there is a client and a site") {
            val groups = arrayOf(screenGroup("downloads.automatic", "Automatic"), screenGroup("downloads.clients", "Clients"))

            fun focused(clients: ThingsModel): String? {
                val things = mapOf(ThingKind.DOWNLOAD_CLIENT to clients, ThingKind.SEARCH_SITE to FakeThings.list)
                return open(
                    serverPage(*groups),
                    model = SettingsPageScreenModel("downloads", things),
                    isTelevision = true,
                ).use { it.focused }
            }
            focused(FakeThings.list) shouldBe "Lights"
            focused(FakeThings.list.copy(items = emptyList())) shouldBe "Set up automatic downloads"
        }

        test("where a setting applies is only told on pages with both") {
            val row = FakeThings.rows.first { it.id == "switch" }
            val scoped = rowGroup("general", row, scope = "On this device")

            fun yours(page: SettingPageModel) = open(settings(listOf(page)), page.id)
            yours(page("playback", "Playback", scoped)).use { it.names shouldContain "On this device" }
            yours(page("device-downloads", "Saved on this device", scoped)).use { it.names shouldNotContain "On this device" }
        }

        test("a page that isn't there") {
            open(settings(isLoadingPages = true)).use { it.names shouldNotContain "Page not found. Choose another page from the settings." }
            open(settings(), "backups").use {
                it.names shouldContain "You can't change these settings. Ask a server administrator for permission."
            }
            open(settings(), "other").use { it.names shouldContain "Page not found. Choose another page from the settings." }
        }

        test("only pages of the server tell that it can't be reached") {
            val row = FakeThings.rows.first { it.id == "switch" }
            val offline = settings(
                you = listOf(page("playback", "Playback", rowGroup("general", row))),
                server = listOf(page("downloads", "Downloads", rowGroup("server", row))),
                connection = SettingsConnection.OFFLINE,
                problem = "Can't reach the server.",
            )
            open(offline).use { it.names shouldContain "Can't reach the server." }
            open(offline, "playback").use { it.names shouldNotContain "Can't reach the server." }
        }

        test("help shows the server and the answers to problem reports") {
            val opened = mutableListOf<Routes>()
            val help = settings(listOf(page("help", "Help and about", screenGroup("help"))))
            val slots = SettingsSlots(serverUrl = "http://192.168.1.10:8888", answeredReports = 1)
            open(help, "help", slots = slots, onOpen = { opened += it }).use { screen ->
                screen.nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text } shouldContainInOrder
                    listOf("Help", "Your problem reports", "Server", "http://192.168.1.10:8888")
                screen.textsOf("Your problem reports") shouldContain "1 answered"
                screen.click("Your problem reports")
            }
            opened shouldBe listOf(Routes.ProblemReports)
        }

        test("a TV shows the address of what only the browser has") {
            val backups = settings(server = listOf(page("backups", "Backups", screenGroup("import", "Import"))))
            open(backups, "backups", slots = SettingsSlots(serverUrl = "http://192.168.1.10:8888/"), isTelevision = true).use { screen ->
                screen.focused shouldBe "Import from another server"
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "http://192.168.1.10:8888/settings/backups#import"
            }
        }

        test("automatic downloads and the import of movies are links to the web client") {
            val slots = SettingsSlots(serverUrl = "http://192.168.1.10:8888")
            val links = listOf(
                Triple("downloads", "downloads.automatic", "Open in the web app"),
                Triple("backups", "program-imports", "Import from Radarr, Sonarr or Prowlarr"),
            )
            links.forEach { (id, group, title) ->
                val shown = settings(server = listOf(page(id, "Page", screenGroup(group, "Group"))))
                open(shown, id, slots = slots, isTelevision = true).use { screen ->
                    screen.focused shouldBe title
                    screen.press(Key.DirectionCenter)
                    screen.names shouldContain "http://192.168.1.10:8888/settings/$id#$group"
                }
            }
        }
    })
