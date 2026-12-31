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
package anystream.ui.forms

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingFold
import anystream.presentation.settings.things.ThingGroup
import anystream.presentation.settings.things.ThingItem
import anystream.presentation.settings.things.ThingPage
import anystream.presentation.settings.things.ThingQuestion
import anystream.presentation.settings.things.ThingRow
import anystream.presentation.settings.things.ThingState
import anystream.presentation.settings.things.ThingsModel
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.pages.Changing
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

class ThingScreenTest :
    FunSpec({
        val events = mutableListOf<String>()

        fun Device.page(
            page: ThingPage? = FakeThings.page,
            model: ThingsModel = FakeThings.list.copy(feedback = null),
        ) = show { ThingScreen(model.copy(open = page), onBackClick = { events += "back" }) }

        fun Device.list(model: ThingsModel = FakeThings.list) =
            show { SettingsGroup("Webhooks") { ThingListItems(model, onOpen = { events += it }) } }

        beforeTest { events.clear() }

        Device.entries.forEach { device ->
            test("a thing shows all its topics on a ${device.name.lowercase()}") {
                device.page().use { screen ->
                    screen.names shouldContainAll
                        listOf("Lights", "The last message didn't arrive.", "On", "Address", "Permissions", "Advanced (1)")
                    screen.names shouldNotContain "Name"
                    screen.click("Advanced (1)")
                    screen.names shouldContain "Name"
                }
            }
        }

        test("a remote control starts in the first row and reaches the last one") {
            Device.TELEVISION.page().use { screen ->
                screen.focused shouldBe "On"
                screen.moveTo("Delete webhook", Key.DirectionDown)
            }
        }

        test("a remote control reads a request to join, and answers it") {
            val actions = listOf("Join", "Decline").map { title -> ThingRow.Run(ThingAction(title, title) { events += title }) }
            val groups = listOf(
                ThingGroup(null, null, listOf(ThingRow.Info(null, "People in Drew's household can switch to your profile."))),
                ThingGroup(null, null, actions),
                ThingGroup(null, null, listOf(ThingRow.Run(FakeThings.action("block", "Block Drew", isDangerous = true)))),
            )
            val page = ThingPage("request-1", "Drew asks you to join their household", null, "person", FakeThings.kim, groups = groups)
            Device.TELEVISION.page(page).use { screen ->
                screen.moveTo("Block Drew", Key.DirectionDown)
                screen.moveTo("Join", Key.DirectionUp)
                screen.press(Key.Enter)
            }
            events shouldBe listOf("Join")
        }

        test("a remote control withdraws a request from the menu of the list") {
            val withdraw = ThingAction("withdraw", "Withdraw") { events += "withdraw" }
            val item = ThingItem(
                id = "request-1",
                title = "Kim",
                text = "Waiting for an answer",
                icon = "person",
                person = FakeThings.kim,
                actions = listOf(withdraw),
                canOpen = false,
            )
            Device.TELEVISION.list(FakeThings.list.copy(items = listOf(item), banner = null)).use { screen ->
                screen.moveTo("More for Kim", Key.DirectionRight)
                screen.press(Key.Enter)
                screen.advance(1.seconds)
                screen.moveTo("Withdraw", Key.DirectionDown)
                screen.press(Key.Enter)
            }
            events shouldBe listOf("withdraw")
        }

        test("a remote control doesn't start at what removes a folder") {
            val folders = ThingGroup(
                title = "Folders",
                help = null,
                rows = listOf(
                    ThingRow.Entry("/media/movies", "folder", FakeThings.action("remove", "Remove", isDangerous = true)),
                    ThingRow.Run(FakeThings.action("add", "Add folder")),
                ),
            )
            Device.TELEVISION.page(FakeThings.page.copy(groups = listOf(folders))).use { it.focused shouldBe "Add folder" }
        }

        test("the focus moves to what takes the place of a deleted thing") {
            // Each has its title as its name.
            val items = FakeThings.items.filter { it.canOpen && it.state in listOf(ThingState.NORMAL, ThingState.OFF) }
            val shown = Changing(items)
            Device.TELEVISION.show { ThingListItems(FakeThings.list.copy(items = shown.value), onOpen = {}) }.use { screen ->
                screen.moveTo("Phone", Key.DirectionDown)
                shown.value = items - items[1]
                screen.advance(1.seconds)
                screen.focused shouldBe items[2].title
            }
        }

        test("an empty list starts where something is added") {
            val model = FakeThings.list.copy(items = emptyList(), banner = null)
            Device.TELEVISION.show { ThingListItems(model, onOpen = {}, isFirst = true) }.use { it.focused shouldBe "Add webhook" }
        }

        test("a topic opens its form above the page") {
            val form = FakeThings.form("Address", listOf(nameRow()), onDismiss = { events += "dismiss" })
            Device.PHONE.page(FakeThings.page.copy(form = form)).use { screen ->
                screen.names shouldContain "Save"
                screen.click("Close")
                screen.click("Discard")
            }
            events shouldBe listOf("dismiss")
        }

        test("a locked topic tells why and can't be opened") {
            val row = ThingRow.Topic("role", "Permissions", "Watch", lockedBy = "The sign-in provider decides.") { events += "open" }
            Device.PHONE.page(FakeThings.page.copy(groups = listOf(ThingGroup(null, null, listOf(row))))).use { screen ->
                screen.names shouldContain "Permissions"
                screen.click("Permissions")
            }
            events.shouldBeEmpty()
        }

        test("a question starts with what changes nothing") {
            val question = ThingQuestion(
                title = "Delete Lights?",
                text = null,
                confirm = "Delete",
                onConfirm = { events += "delete" },
                onDismiss = { events += "stay" },
            )
            Device.TELEVISION.page(FakeThings.page.copy(question = question)).use { screen ->
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
            }
            events shouldBe listOf("delete")
        }

        test("nothing is shown twice while it loads or after that failed") {
            Device.PHONE.page(page = null, FakeThings.list.copy(items = null, feedback = null)).use { screen ->
                screen.names shouldNotContain "Try again"
            }
            val failed = FakeThings.list.copy(items = null, hasFailed = true, feedback = null, onRetry = { events += "retry" })
            Device.PHONE.page(page = null, failed).use { it.click("Try again") }
            events shouldBe listOf("retry")
        }

        test("a TV looks for what was entered on a phone") {
            val server = FormServer("http://192.168.1.10/settings/integrations") { FolderContent.Unreadable }
            val model = FakeThings.list.copy(
                feedback = null,
                open = FakeThings.page.copy(form = FakeThings.form("Name", listOf(nameRow()))),
                onRetry = { events += "retry" },
            )
            Device.TELEVISION
                .show {
                    CompositionLocalProvider(LocalFormServer provides server) { ThingScreen(model, null) }
                }.use { screen ->
                    events.shouldBeEmpty()
                    screen.advance(31.seconds)
                    events shouldBe listOf("retry")
                }
        }

        test("a list opens its things and has their actions in a menu") {
            Device.PHONE.list().use { screen ->
                screen.names shouldContainAll listOf("Lights", "Phone", "Add webhook", "Look for new ones", "Cancel restore")
                screen.click("Lights")
                screen.node("Invite").config.getOrNull(SemanticsProperties.Role) shouldBe null
                val named = screen.names.count { it == "Lights" }
                screen.click("More for Lights")
                screen.names shouldContain "Send a test"
                // The menu says whose it is.
                screen.names.count { it == "Lights" } shouldBe named + 1
            }
            events shouldBe listOf("lights")
        }

        test("what is over is only shown when somebody asks for it") {
            val past = ThingItem("old", "Family", "Watch · 3 of 3 used", ThingState.OFF, "envelope", canOpen = true)
            val list = FakeThings.list.copy(fold = ThingFold("Past invites", listOf(past)))
            Device.PHONE.list(list).use { screen ->
                screen.names shouldNotContain "Family"
                screen.click("Past invites (1)")
                screen.click("Family")
            }
            Device.TELEVISION.list(list).use { screen ->
                screen.moveTo("Past invites (1)", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.moveTo("Family", Key.DirectionDown)
            }
            events shouldBe listOf("old")
        }

        Device.entries.forEach { device ->
            test("a link has a code to scan on a ${device.name.lowercase()}") {
                val url = "https://media.example.org/signup?inviteCode=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
                val groups = listOf(
                    ThingGroup(null, "The link can be used to create 10 accounts.", listOf(ThingRow.Link("Join my server", url))),
                    ThingGroup("Accounts", null, listOf(ThingRow.Topic("kim", "Kim", "29 December") {})),
                )
                val page = ThingPage("family", "Family", "Watch · 1 of 10 used · Expires in 12 days", "envelope", groups = groups)
                device.page(page).use { screen ->
                    // Drawn on another thread.
                    eventually(10.seconds) {
                        screen.advance(1.seconds)
                        screen.names shouldContain "QR code of the link"
                    }
                    screen.names shouldContain url
                    if (device == Device.TELEVISION) {
                        screen.names shouldNotContain "Copy"
                        screen.moveTo("Kim", Key.DirectionDown)
                    }
                }
            }
        }

        test("a list without things tells what they are for") {
            Device.PHONE.list(FakeThings.list.copy(items = emptyList())).use { screen ->
                screen.names shouldContainAll listOf("No webhooks", "Add webhook")
            }
            Device.PHONE.list(FakeThings.list.copy(isForbidden = true)).use { it.names shouldNotContain "Add webhook" }
        }

        test("a question from the menu of a list is asked there") {
            val page = ThingPage(id = "question", title = "", text = null, icon = "", question = FakeThings.question)
            Device.PHONE.list(FakeThings.list.copy(open = page)).use { it.names shouldContain "Delete Lights?" }
        }
    })
