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
package anystream.ui.policies

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.MetadataId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedStatus
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.media.SeasonEpisodesModel
import anystream.presentation.policies.PolicyEditorModel
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.policies.PolicySetupModel
import anystream.presentation.policies.SeasonGroupModel
import anystream.presentation.policies.SeasonGroupProps
import anystream.presentation.policies.SeasonGroupsModel
import anystream.presentation.server.ServerFeedback
import anystream.routing.Routes
import anystream.ui.ScreenFixture
import anystream.ui.forms.Device
import anystream.ui.forms.show
import anystream.ui.media.MediaScreen
import anystream.ui.requests.ReleaseListScreen
import anystream.ui.requests.releases
import anystream.ui.requests.scoredReleases
import anystream.ui.seasonModel
import anystream.ui.settings.pages.Changing
import anystream.ui.settings.pages.SettingsPageScreen
import anystream.ui.settings.pages.SettingsSlots
import anystream.ui.settings.pages.page
import anystream.ui.settings.pages.screenGroup
import anystream.ui.settings.pages.settings
import anystream.ui.settings.pages.textsOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.inspectors.shouldForAny
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

private val downloads = settings(server = listOf(page("downloads", "Downloads", screenGroup("downloads.quality", "Quality"))))

private fun Device.downloads(slot: PolicySlot) =
    show {
        SettingsPageScreen(
            SettingsPageScreenModel("downloads"),
            downloads,
            onOpen = { _: Routes -> },
            onBackClick = null,
            slots = SettingsSlots(policies = slot),
        )
    }

private fun SeasonGroupModel.labeled(label: String) =
    SeasonGroupModel(
        versionId = WantedVersionId(label),
        label = label,
        title = title,
        text = text,
        group = group,
        options = options,
        onEnterGroup = onEnterGroup,
        replace = replace,
        question = question,
        episodes = episodes,
        isBusy = isBusy,
    )

class PolicyScreensTest :
    FunSpec({
        val events = mutableListOf<String>()
        val onEvent: (String) -> Unit = { events += it }

        fun Device.editor(model: PolicyEditorModel = policyEditor(onEvent = onEvent)) =
            show { PolicyScreen(model, onBackClick = { events += "back" }) }

        fun Device.setup(model: PolicySetupModel) = show { PolicySetupFrame(model, onClose = { events += "close" }) }

        fun Device.season(policies: TitlePolicies) = show { MediaScreen(seasonModel, {}, {}, {}, {}, policies = policies) }

        beforeTest { events.clear() }

        Device.entries.forEach { device ->
            val name = device.name.lowercase()

            test("the downloads show the policies on a $name") {
                device.downloads(PolicySlot(policyList())).use { screen ->
                    screen.names shouldContainAll
                        listOf("Policies", "Second version of shows", "Your policies", "Not used", "Phones")
                }
            }

            test("a policy shows its items and times on a $name") {
                device.editor().use { screen ->
                    screen.names shouldContainAll listOf("Shows", "Language", "Resolution", "Look for a better one", "Save")
                    screen.textsOf("File size") shouldContain "7 points"
                    (("What this would pick" in screen.names) to ("See what it would pick" in screen.names)) shouldBe
                        ((device == Device.TABLET) to (device != Device.TABLET))
                }
            }
        }

        test("a remote control chooses what a policy is used for") {
            Device.TELEVISION.downloads(PolicySlot(policyList(onEvent = onEvent))).use { screen ->
                screen.focused shouldBe "Movies"
                screen.press(Key.DirectionDown)
                screen.press(Key.Enter)
                screen.focused shouldBe "Shows"
                screen.press(Key.DirectionDown)
                screen.press(Key.Enter)
                events shouldBe listOf("Shows: Anime")
                screen.focused shouldBe "Shows"
            }
        }

        test("changes are only discarded after a question") {
            Device.PHONE.editor(policyEditor(hasChanges = true, onEvent = onEvent)).use { screen ->
                screen.goBack()
                screen.click("Discard")
            }
            events shouldBe listOf("discard", "back")
        }

        test("a remote control opens and adds policies") {
            Device.TELEVISION.downloads(PolicySlot(policyList(onEvent = onEvent))).use { screen ->
                screen.moveTo("Phones", Key.DirectionDown)
                screen.press(Key.Enter)
                screen.moveTo("Add policy", Key.DirectionDown)
                screen.press(Key.Enter)
                screen.moveTo("Set up with questions", Key.DirectionDown)
                screen.press(Key.Enter)
            }
            events shouldBe listOf("open Phones", "add", "set up")
        }

        test("the questions come first as long as nothing is set up") {
            Device.TELEVISION.downloads(PolicySlot(policyList(isSetupSuggested = true))).use { it.focused shouldBe "Set up with questions" }
        }

        test("somebody who can't change them only reads the policies") {
            Device.PHONE.downloads(PolicySlot(policyList(canChange = false))).use { screen ->
                screen.names shouldContain "Movies"
                screen.names shouldNotContain "Add policy"
                screen.names shouldNotContain "Set up with questions"
            }
        }

        test("an older server keeps its list of qualities") {
            Device.PHONE.downloads(PolicySlot(PolicyListModel.Unsupported)).use { it.names shouldNotContain "Policies" }
        }

        test("the list tells what was saved") {
            Device.PHONE.downloads(PolicySlot(policyList(), message = "Shows was saved")).use { it.names shouldContain "Shows was saved" }
        }

        test("a remote control changes an item and returns to its row") {
            Device.TELEVISION.editor().use { screen ->
                screen.focused shouldBe "Language"
                screen.press(Key.Enter)
                screen.focused shouldBe "Highest"
                screen.press(Key.DirectionLeft)
                screen.press(Key.Enter)
                events shouldBe listOf("importance High")
                screen.goBack()
                screen.focused shouldBe "Language"
            }
        }

        test("a remote control moves and removes choices") {
            Device.TELEVISION.editor().use { screen ->
                screen.press(Key.Enter)
                screen.moveTo("More for French", Key.DirectionDown)
                screen.moveTo("Move French down", Key.DirectionLeft)
                screen.press(Key.Enter)
                screen.moveTo("More for French", Key.DirectionRight)
                screen.press(Key.Enter)
                screen.moveTo("Remove", Key.DirectionDown)
                screen.press(Key.Enter)
            }
            events shouldBe listOf("down French", "remove French")
        }

        test("the focus stays with a choice that moves") {
            val names = Changing(listOf("French", "English", "German"))
            Device.TELEVISION.show { PolicyItemFrame(policyItem(choices = names.value), onClose = {}) }.use { screen ->
                screen.moveTo("More for French", Key.DirectionDown)
                screen.moveTo("Move French down", Key.DirectionLeft)
                names.value = listOf("English", "French", "German")
                screen.advance(1.seconds)
                screen.focused shouldBe "Move French down"
                names.value = listOf("English", "German", "French")
                screen.advance(1.seconds)
                screen.focused shouldBe "Move French down"
            }
        }

        test("the focus stays with the choices when one is removed") {
            val names = Changing(listOf("French", "English"))
            val item = { policyItem(choices = names.value) { if (it.startsWith("remove")) names.value = listOf("English") } }
            Device.TELEVISION.show { PolicyItemFrame(item(), onClose = {}) }.use { screen ->
                screen.moveTo("More for French", Key.DirectionDown)
                screen.press(Key.Enter)
                screen.moveTo("Remove", Key.DirectionDown)
                screen.press(Key.Enter)
                screen.names shouldNotContain "French"
                listOf("Move English up", "Move English down", "More for English") shouldContain screen.focused
            }
        }

        test("a remote control adds a language from the list") {
            Device.TELEVISION.editor().use { screen ->
                screen.press(Key.Enter)
                screen.moveTo("Add a language", Key.DirectionDown)
                screen.press(Key.Enter)
                screen.focused shouldBe "Arabic"
                screen.press(Key.DirectionDown)
                screen.press(Key.Enter)
                events shouldBe listOf("add Chinese")
                screen.focused shouldBe "Add a language"
            }
        }

        test("a long list can be searched") {
            Device.PHONE.editor().use { screen ->
                screen.click("Language")
                screen.click("Add a language")
                screen.enterText("jap")
                screen.names shouldNotContain "Korean"
                screen.click("Japanese")
            }
            events shouldBe listOf("add Japanese")
        }

        test("the name of a group is entered") {
            Device.PHONE.editor(policyEditor(listOf(policyItem(textInput = "Name of the group", onEvent = onEvent)))).use { screen ->
                screen.click("Language")
                screen.enterText("LYNX")
                screen.click("Add")
            }
            events shouldBe listOf("add LYNX")
        }

        test("what was added opens at once") {
            val shown = Changing(policyEditor())
            Device.PHONE.show { PolicyScreen(shown.value, onBackClick = {}) }.use { screen ->
                screen.names shouldNotContain "Done"
                shown.value = policyEditor(items = listOf(policyItem(), policyItem(9, "Sound")), addedId = 9)
                screen.advance(1.seconds)
                screen.names shouldContain "Done"
                screen.names shouldContain "If the first choice isn't there"
            }
        }

        test("right leads to saving with a remote control") {
            Device.TELEVISION.editor(policyEditor(hasChanges = true, onEvent = onEvent)).use { screen ->
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Save"
                screen.press(Key.Enter)
                screen.moveTo("See what it would pick", Key.DirectionLeft)
                screen.press(Key.Enter)
                screen.names shouldContain "What this would pick"
            }
            events shouldBe listOf("save")
        }

        test("changes aren't lost by accident") {
            Device.PHONE.editor(policyEditor(hasChanges = true)).use { screen ->
                screen.goBack()
                events.shouldBeEmpty()
                screen.click("Keep editing")
                screen.goBack()
                screen.click("Discard")
            }
            events shouldBe listOf("back")
        }

        test("a time is changed with its unit") {
            Device.PHONE.editor().use { screen ->
                screen.click("Look for a better one")
                screen.enterText("3")
            }
            events shouldBe listOf("replace 3")
        }

        test("files are only replaced when somebody wants it") {
            Device.TELEVISION.editor(policyEditor(offer = policyOffer(onEvent))).use { screen ->
                screen.focused shouldBe "Keep my files"
                screen.press(Key.Enter)
                screen.moveTo("Replace 3 files", Key.DirectionRight)
                screen.press(Key.Enter)
            }
            events shouldBe listOf("keep", "replace")
        }

        test("closing the offer keeps the files") {
            Device.PHONE.editor(policyEditor(offer = policyOffer(onEvent))).use { it.goBack() }
            events shouldBe listOf("keep")
        }

        test("an answer leads on with a remote control") {
            Device.TELEVISION.setup(setupQuestion(index = 1, onEvent)).use { screen ->
                screen.focused shouldBe "1080p"
                screen.press(Key.DirectionDown)
                screen.press(Key.Enter)
            }
            events shouldBe listOf("answer 720p", "next")
        }

        test("the questions have buttons on a phone") {
            Device.PHONE.setup(setupQuestion(onEvent = onEvent)).use { screen ->
                screen.click("720p")
                screen.click("Next")
                screen.click("Skip for now")
            }
            events shouldBe listOf("answer 720p", "next", "back")
        }

        test("the result of the questions is saved") {
            Device.PHONE.setup(setupResult(onEvent)).use { screen ->
                screen.names shouldContainAll listOf("Movies and shows are in 1080p.", "French + English", "No release fits")
                screen.click("Save and start")
            }
            events shouldBe listOf("save")
        }

        test("a season tells which group it follows") {
            Device.entries.forEach { device ->
                device.season(TitlePolicies(season = seasonGroups())).use { screen ->
                    screen.names shouldContain "Release group: FOX"
                    screen.names shouldNotContain "Replace other episodes"
                    screen.click("Release group: FOX")
                    screen.names shouldContainAll listOf("This season follows FOX", "Change group", "Replace other episodes")
                }
            }
        }

        test("the page of a show knows which episodes of its season wait") {
            val response = seasonModel.response as SeasonResponse
            val statuses = mapOf(MetadataId("e2") to WantedStatus(WantedState.WAITING))
            val show = seasonModel.copy(
                response = TvShowResponse(response.show, listOf(response.season)),
                seasonEpisodes = SeasonEpisodesModel(response.season, seasonModel.episodes, statuses),
            )
            show.seasonProps(response.show.id) shouldBe SeasonGroupProps(response.show.id, season = 1, statuses)
        }

        test("an episode tells about each version") {
            val first = seasonGroups().versions.single()
            val versions = SeasonGroupsModel(listOf(first.labeled("HD"), first.labeled("4K")), ServerFeedback())
            Device.entries.forEach { device ->
                // High enough for the episodes below the groups.
                ScreenFixture(
                    width = device.width,
                    height = 1600,
                    isTelevision = device == Device.TELEVISION,
                    hasTabs = false,
                    screens = mapOf(
                        "season" to { MediaScreen(seasonModel, {}, {}, {}, {}, policies = TitlePolicies(season = versions)) },
                    ),
                ).use { screen ->
                    screen.names shouldContainAll listOf("Release group: HD · FOX", "Release group: 4K · FOX")
                    // The cards of a TV are read as one text.
                    val texts = screen.nodes.flatMap { node ->
                        node.config
                            .getOrNull(SemanticsProperties.Text)
                            .orEmpty()
                            .map { it.text }
                    }
                    listOf("HD · FOX", "4K · FOX").forEach { line -> (texts + screen.names).shouldForAny { it shouldContain line } }
                }
            }
        }

        test("only the first of very many choices are shown") {
            val many = (1..370).map { "Language $it" }
            Device.PHONE.editor(policyEditor(listOf(policyItem(addable = many, onEvent = onEvent)))).use { screen ->
                screen.click("Language")
                screen.click("Add a language")
                screen.names.count { it.startsWith("Language ") } shouldBe 50
                screen.names shouldContain "Search to find more."
                screen.enterText("Language 370")
                screen.names shouldNotContain "Search to find more."
                screen.click("Language 370")
            }
            events shouldBe listOf("add Language 370")
        }

        test("a remote control changes the group of a season") {
            Device.TELEVISION.season(TitlePolicies(season = seasonGroups(onEvent))).use { screen ->
                // The episodes come first, the button is above all of them.
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionRight)
                screen.moveTo("Release group: FOX", Key.DirectionUp)
                screen.press(Key.Enter)
                screen.moveTo("FOX", Key.DirectionDown)
                screen.press(Key.DirectionDown)
                screen.press(Key.Enter)
                events shouldBe listOf("group LYNX")
                screen.focused shouldBe "Release group: FOX"
            }
        }

        test("the menu of a title has its policy") {
            Device.PHONE.season(TitlePolicies(title = titlePolicy(onEvent))).use { screen ->
                screen.click("More")
                screen.click("Download policy")
                screen.click("Yes")
                screen.click("Replace files from before")
            }
            events shouldBe listOf("anime Yes", "own files true")
        }

        test("releases tell how well they fit") {
            Device.entries.forEach { device ->
                device.show { ReleaseListScreen(releases.copy(releases = scoredReleases)) }.use { screen: ScreenFixture ->
                    screen.names shouldContainAll listOf("FOX", "Why this one")
                    screen.textsOf("FOX") shouldContain "93% · Best match"
                    ("Language: French" in screen.names) shouldBe (device == Device.TABLET)
                }
            }
        }

        test("a remote control reads why a release is the best") {
            Device.TELEVISION.show { ReleaseListScreen(releases.copy(releases = scoredReleases)) }.use { screen ->
                screen.click("FOX")
                screen.names shouldContain "Language: French"
            }
        }
    })
