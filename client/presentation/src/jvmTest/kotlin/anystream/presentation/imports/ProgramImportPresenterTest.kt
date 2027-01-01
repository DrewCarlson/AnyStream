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
package anystream.presentation.imports

import anystream.client.json
import anystream.models.AutomationMode
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportSourceId
import anystream.models.LibraryId
import anystream.models.QualityProfileId
import anystream.models.api.AutomationInfo
import anystream.models.api.ConnectProgramBody
import anystream.models.api.HandOverBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramFolder
import anystream.models.api.ProgramFolderSuggestion
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewCount
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewPage
import anystream.models.api.ProgramProfile
import anystream.models.api.ProgramSelection
import anystream.models.api.ProgramSiteChoice
import anystream.models.api.ProgramSource
import anystream.models.api.ProgramSourcesResponse
import anystream.models.api.QualityProfilesResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val IMPORTS = "/api/admin/program-imports"
private const val PREVIEW = "$IMPORTS/preview"
private const val TITLES = "$PREVIEW/titles"
private const val RUN = "$PREVIEW/import"
private const val HANDOVER = "$IMPORTS/src/handover"
private val source = ProgramSource(
    id = ImportSourceId("src"),
    program = ImportProgram.RADARR,
    name = "Radarr",
    address = "http://radarr.test",
    importedAt = Clock.System.now(),
    managedCount = 20,
)

class ProgramImportPresenterTest :
    FunSpec({
        fun movie(
            key: String,
            group: ProgramPreviewGroup,
        ) = ProgramPreviewItem(key, ImportRecordKind.MOVIE, group, key)

        val new = movie("new", ProgramPreviewGroup.NEW)
        val removed = movie("removed", ProgramPreviewGroup.REMOVED_THERE)
        val conflict = movie("conflict", ProgramPreviewGroup.BOTH_CHANGED)
        val profile = ProgramPreviewItem("profile", ImportRecordKind.PROFILE, ProgramPreviewGroup.NEW, "HD")
        val preview = ProgramPreview(
            id = "p",
            program = ImportProgram.RADARR,
            titleCounts = listOf(
                ProgramPreviewCount(ProgramPreviewGroup.NEW, 10),
                ProgramPreviewCount(ProgramPreviewGroup.REMOVED_THERE, 3),
                ProgramPreviewCount(ProgramPreviewGroup.UNCHANGED, 7),
            ),
            others = listOf(profile),
        )

        fun folder(
            path: String,
            found: Int,
        ) = ProgramFolder(path, 5, listOf(ProgramFolderSuggestion("/media$path", LibraryId("m"), "Movies", found, checkedCount = 20)))

        fun server(vararg sources: ProgramSource) =
            FakeServer().apply {
                answer(IMPORTS, ProgramSourcesResponse(sources.toList()))
                answer(
                    "$IMPORTS/connect",
                    ProgramConnectionInfo(
                        connectionId = "c",
                        program = ImportProgram.RADARR,
                        name = "Radarr",
                        folders = listOf(folder("/movies", 20), folder("/other", 0)),
                        profiles = listOf(ProgramProfile(4, "HD"), ProgramProfile(5, "4K", suggestedId = QualityProfileId("uhd"))),
                    ),
                )
                answer("/api/quality-profiles", QualityProfilesResponse(emptyList()))
                answer(PREVIEW, preview)
                answer(TITLES, ProgramPreviewPage(listOf(new, removed)))
                answer(RUN, "")
                bodies["$IMPORTS/connections/c"] = { "" }
                bodies["$IMPORTS/run"] = { "" }
            }

        fun FakeServer.show(block: suspend (suspend ((ProgramImportModel) -> Boolean) -> ProgramImportModel) -> Unit) {
            val presenter = ProgramImportPresenter(client())
            present({ presenter.model(ProgramImportProps) }) { models -> block { models.awaitModel(it) } }
        }

        // The steps are a state of their own, so the model of the page stays the same.
        suspend fun until(condition: () -> Boolean) = withTimeout(1.minutes) { while (!condition()) delay(50.milliseconds) }

        suspend fun ProgramImportSteps.connect() {
            enterAddress(" http://radarr.test ")
            enterKey("secret")
            goOn()
            until { !isBusy }
        }

        suspend fun ProgramImportSteps.toPreview(program: ImportProgram = ImportProgram.RADARR) {
            choose(program)
            connect()
            if (program != ImportProgram.PROWLARR) {
                goOn()
                goOn()
            }
            until { canChoose && titles.items.isNotEmpty() }
        }

        test("the folders with the files are preselected and the key is forgotten") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.canGoOn shouldBe false
                steps.connect()
                steps.step shouldBe ProgramImportStep.FOLDERS
                steps.key shouldBe ""
                steps.folders shouldBe mapOf("/movies" to "/media/movies", "/other" to null)
                steps.chooseFolder("/other", "/media/more")
                steps.goOn()
                steps.goOn()
                until { steps.canChoose }
            }
            server.sent<ConnectProgramBody>(HttpMethod.Post, "$IMPORTS/connect").single().run {
                address shouldBe "http://radarr.test"
                key shouldBe "secret"
            }
            val body = server.sent<PreviewProgramBody>(HttpMethod.Post, PREVIEW).single()
            body.folders.map { it.path to it.serverPath } shouldContainExactly
                listOf("/movies" to "/media/movies", "/other" to "/media/more")
            body.profiles shouldBe mapOf(5 to QualityProfileId("uhd"))
        }

        test("a wrong key is told and the step stays") {
            val server = server()
            server.bodies["$IMPORTS/connect"] = { "Radarr didn't accept the API key." }
            server.contentTypes["$IMPORTS/connect"] = "text/plain"
            server.statuses["$IMPORTS/connect"] = HttpStatusCode.UnprocessableEntity
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.connect()
                steps.step shouldBe ProgramImportStep.CONNECT
                steps.error.shouldNotBeNull() shouldNotContain "secret"
                steps.canGoOn shouldBe true
            }
        }

        test("new movies are preselected, and only what differs is sent") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview()
                steps.selectedTitles shouldBe 10
                steps.isSelected(new) shouldBe true
                steps.isSelected(conflict) shouldBe false
                steps.isSelected(profile) shouldBe true
                steps.select(new, false)
                steps.select(conflict, true)
                steps.select(profile, false)
                steps.selectedTitles shouldBe 10
                steps.goOn()
                until { steps.step == ProgramImportStep.RESULT }
            }
            server.sent<ImportProgramBody>(HttpMethod.Post, RUN).single() shouldBe
                ImportProgramBody("p", ProgramSelection(selected = setOf("conflict"), deselected = setOf("new", "profile")))
        }

        test("a whole group is left out without the profiles of the same group") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview()
                steps.select(new, false)
                steps.selectGroup(ProgramPreviewGroup.NEW, false)
                steps.selectedTitles shouldBe 0
                steps.goOn()
                until { steps.step == ProgramImportStep.RESULT }
            }
            server.sent<ImportProgramBody>(HttpMethod.Post, RUN).single().selection shouldBe
                ProgramSelection(selected = setOf("profile"), groups = mapOf("NEW" to false))
        }

        test("nothing can be chosen before it's known whether it is the same program") {
            val server = server()
            server.answer(PREVIEW, ProgramPreview("p", ImportProgram.RADARR, asksIfSame = true))
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.connect()
                steps.goOn()
                steps.goOn()
                until { steps.preview?.asksIfSame == true && !steps.isBusy }
                steps.canChoose shouldBe false
                steps.canGoOn shouldBe false
                server.answer(PREVIEW, preview)
                steps.answerIfSame(true)
                until { steps.canChoose }
            }
            server.sent<PreviewProgramBody>(HttpMethod.Post, PREVIEW).map { it.isSame } shouldContainExactly listOf(null, true)
        }

        test("an import without changes is possible once something was imported, as switching over needs a recent one") {
            for ((sourceId, isPossible) in listOf(null to false, source.id to true)) {
                val server = server()
                server.answer(
                    "$IMPORTS/connect",
                    ProgramConnectionInfo(connectionId = "c", program = ImportProgram.RADARR, name = "Radarr", sourceId = sourceId),
                )
                val unchanged = listOf(ProgramPreviewCount(ProgramPreviewGroup.UNCHANGED, 7))
                server.answer(PREVIEW, ProgramPreview("p", ImportProgram.RADARR, titleCounts = unchanged))
                server.show { await ->
                    await { it.sources != null }.onImport(null)
                    val steps = await { it.steps != null }.steps.shouldNotBeNull()
                    steps.connect()
                    steps.goOn()
                    steps.goOn()
                    until { steps.canChoose && !steps.isBusy }
                    steps.selectedTitles shouldBe 0
                    steps.canGoOn shouldBe isPossible
                }
            }
        }

        test("going back keeps what was chosen, also when it's in another group afterwards") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview()
                steps.select(new, false)
                steps.select(profile, false)
                steps.selectGroup(ProgramPreviewGroup.REMOVED_THERE, true)
                steps.selectedTitles shouldBe 12
                steps.goBack()
                steps.step shouldBe ProgramImportStep.QUALITY
                steps.goOn()
                until { steps.canChoose && steps.titles.items.isNotEmpty() }
                steps.selectedTitles shouldBe 12
                steps.isSelected(profile) shouldBe false

                val impossible = movie("new", ProgramPreviewGroup.NOT_POSSIBLE)
                server.answer(TITLES, ProgramPreviewPage(listOf(impossible, removed)))
                steps.goBack()
                steps.goOn()
                until { steps.canChoose && steps.selectedTitles == 13 }
                steps.selectedTitles shouldBe 13
            }
        }

        test("every choice is sent while nobody knows the groups of the new preview") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview()
                // The same as without a choice, but only in these groups.
                steps.select(new, true)
                steps.select(removed, false)
                steps.goBack()
                server.statuses[TITLES] = HttpStatusCode.BadGateway
                steps.goOn()
                until { steps.canGoOn && steps.step == ProgramImportStep.PREVIEW && steps.titles.failed }
                steps.goOn()
                until { steps.step == ProgramImportStep.RESULT }
            }
            server.sent<ImportProgramBody>(HttpMethod.Post, RUN).single().selection shouldBe
                ProgramSelection(selected = setOf("new"), deselected = setOf("removed"))
        }

        test("a preview that the server lost ends, and can be made again") {
            val server = server()
            server.answer(PREVIEW, ProgramPreview("p", ImportProgram.RADARR, isRunning = true))
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.connect()
                steps.goOn()
                steps.goOn()
                until { steps.preview?.isRunning == true && !steps.isBusy }
                server.bodies[PREVIEW] = { "" }
                server.statuses[PREVIEW] = HttpStatusCode.NoContent
                until { steps.step == ProgramImportStep.QUALITY }
                steps.error shouldBe "The preview has ended. Try again."
                steps.preview.shouldBeNull()
                val asked = server.count(HttpMethod.Get, PREVIEW)
                delay(5.seconds)
                server.count(HttpMethod.Get, PREVIEW) shouldBe asked

                server.statuses -= PREVIEW
                server.answer(PREVIEW, preview)
                steps.goOn()
                until { steps.canChoose }
                steps.error.shouldBeNull()
            }
        }

        test("a preview goes on after a short break of the connection") {
            val server = server()
            server.answer(PREVIEW, ProgramPreview("p", ImportProgram.RADARR, isRunning = true))
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.connect()
                steps.goOn()
                steps.goOn()
                until { steps.preview?.isRunning == true && !steps.isBusy }
                server.statuses[PREVIEW] = HttpStatusCode.BadGateway
                delay(3.seconds)
                steps.step shouldBe ProgramImportStep.PREVIEW
                server.statuses -= PREVIEW
                server.answer(PREVIEW, preview)
                until { steps.canChoose }
            }
        }

        test("what was changed in both can't be chosen, except for file names") {
            val server = server()
            val names = ProgramPreviewItem("names:m", null, ProgramPreviewGroup.BOTH_CHANGED, "Movies")
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview()
                steps.canSelect(conflict) shouldBe false
                steps.select(conflict, true)
                steps.isSelected(conflict) shouldBe false
                steps.canSelect(names) shouldBe true
                ProgramPreviewGroup.BOTH_CHANGED.isSelectable shouldBe false
                conflict.notSelectableText shouldBe "What you have set in AnyStream stays."
                names.notSelectableText.shouldBeNull()
                movie("same", ProgramPreviewGroup.UNCHANGED).notSelectableText shouldBe "AnyStream has it already."
            }
        }

        test("who takes care of the movies depends on whether they were switched over") {
            fun source(
                handedOverAt: Instant?,
                problemCount: Int,
            ) = ProgramSource(
                ImportSourceId("src"),
                ImportProgram.RADARR,
                "Radarr",
                "http://radarr.test",
                handedOverAt = handedOverAt,
                problemCount = problemCount,
            )
            val before = "Radarr keeps taking care of these movies until you switch over."
            null.keepsText("Radarr") shouldBe before
            source(null, 0).keepsText("Radarr") shouldBe before
            source(Instant.fromEpochSeconds(1), 0).keepsText("Radarr") shouldBe
                "AnyStream already takes care of the movies that you switched over. Radarr only takes care of new ones."
            source(null, 0).problemText().shouldBeNull()
            source(null, 2).problemText() shouldBe "2 items weren't fully imported. You find them in the menu of Radarr."
        }

        test("the key isn't needed again while the connection is there") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.connect()
                steps.chooseFolder("/other", "/media/more")
                steps.goBack()
                steps.canGoOn shouldBe true
                steps.goOn()
                steps.step shouldBe ProgramImportStep.FOLDERS
                steps.folders["/other"] shouldBe "/media/more"
                server.count(HttpMethod.Post, "$IMPORTS/connect") shouldBe 1

                steps.goBack()
                steps.choose(ImportProgram.PROWLARR)
                steps.connection.shouldBeNull()
                steps.name shouldBe "Prowlarr"
                steps.canGoOn shouldBe false
                until { server.count(HttpMethod.Delete, "$IMPORTS/connections/c") == 1 }
            }
        }

        test("an import whose state can't be loaded at first is followed anyway") {
            val server = server()
            val old = ProgramSourcesResponse(run = ProgramImportRun(ImportProgram.RADARR, isRunning = false))
            server.answer(IMPORTS, old)
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview()
                server.statuses[IMPORTS] = HttpStatusCode.BadGateway
                steps.goOn()
                await { it.hasFailed }
                steps.step shouldBe ProgramImportStep.RESULT
                steps.isFollowed shouldBe false
                server.answer(IMPORTS, ProgramSourcesResponse(run = ProgramImportRun(ImportProgram.RADARR, isRunning = true)))
                server.statuses -= IMPORTS
                await { it.run?.isRunning == true }
                until { steps.isFollowed }
            }
        }

        test("leaving the steps ends the connection") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val model = await { it.steps != null }
                model.steps.shouldNotBeNull().connect()
                model.onCloseSteps()
                await { it.steps == null }
                until { server.count(HttpMethod.Delete, "$IMPORTS/connections/c") == 1 }
            }
        }

        test("sites have neither folders nor quality") {
            val server = server()
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.choose(ImportProgram.PROWLARR)
                steps.steps.map { it.label } shouldContainExactly listOf("Connect", "Preview", "Result")
                steps.connect()
                steps.step shouldBe ProgramImportStep.PREVIEW
                steps.goBack()
                steps.step shouldBe ProgramImportStep.CONNECT
            }
        }

        test("the movies are only taken over once the other program is off") {
            val server = server(source)
            server.answer(HANDOVER, ProgramHandoverInfo(managedCount = 20, missingCount = 3, hasRecentImport = true, isAnswering = true))
            server.answer("/api/automation", AutomationInfo(AutomationMode.SUGGEST))
            server.show { await ->
                await { it.sources?.isNotEmpty() == true }.onHandOver(source)
                val handover = await { it.handover?.info != null }.handover.shouldNotBeNull()
                handover.canConfirm shouldBe false
                handover.includesMissing shouldBe false
                handover.mode shouldBe AutomationMode.SUGGEST
                handover.onTurnedOffChange(true)
                await { it.handover?.canConfirm == true }.handover!!.onConfirm()
                await { it.handover == null && it.feedback.message != null }.feedback.message shouldBe
                    "AnyStream takes care of the movies now. " +
                    "Automatic downloads are set to Suggest, so you choose each release yourself."
            }
            server.sent<HandOverBody>(HttpMethod.Post, HANDOVER).single() shouldBe HandOverBody(includesMissing = false, isTurnedOff = true)
        }

        test("an old import has to be done again first") {
            val server = server(source)
            server.answer(HANDOVER, ProgramHandoverInfo(managedCount = 20))
            server.show { await ->
                await { it.sources?.isNotEmpty() == true }.onHandOver(source)
                val model = await { it.handover?.info != null }
                model.handover!!.canConfirm shouldBe false
                model.onImport(source)
                val again = await { it.handover == null && it.steps != null }.steps.shouldNotBeNull()
                again.address shouldBe source.address
            }
        }

        test("a running import is followed until it ends") {
            val server = server()
            server.answer(IMPORTS, ProgramSourcesResponse(run = ProgramImportRun(ImportProgram.RADARR, isRunning = true, step = "Movies")))
            server.show { await ->
                await { it.run?.isRunning == true }
                server.answer(IMPORTS, ProgramSourcesResponse(listOf(source), ProgramImportRun(ImportProgram.RADARR, isRunning = false)))
                val model = await { it.run?.isRunning == false }
                model.run!!.stateText() shouldBe "Import finished"
                model.sources?.size shouldBe 1
            }
        }

        test("what the server preselects by itself is only sent when it's changed") {
            val show = ProgramPreviewItem("show", ImportRecordKind.SHOW, ProgramPreviewGroup.NEW, "Harbor", isPreselected = true)
            val doubtful = ProgramPreviewItem("doubtful", ImportRecordKind.SHOW, ProgramPreviewGroup.NEW, "Pier", isPreselected = false)
            val server = server()
            val counts = listOf(ProgramPreviewCount(ProgramPreviewGroup.NEW, 10, preselectedCount = 8))
            server.answer(PREVIEW, ProgramPreview("p", ImportProgram.SONARR, titleCounts = counts))
            server.answer(TITLES, ProgramPreviewPage(listOf(show, doubtful)))
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.choose(ImportProgram.SONARR)
                steps.toPreview()
                steps.selectedTitles shouldBe 8
                steps.isGroupSelected(ProgramPreviewGroup.NEW) shouldBe false
                steps.isSelected(show) shouldBe true
                steps.isSelected(doubtful) shouldBe false
                steps.selectGroup(ProgramPreviewGroup.NEW, true)
                steps.selectedTitles shouldBe 10
                steps.isGroupSelected(ProgramPreviewGroup.NEW) shouldBe true
                steps.select(doubtful, false)
                steps.isGroupSelected(ProgramPreviewGroup.NEW) shouldBe false
                steps.selectGroup(ProgramPreviewGroup.NEW, true)
                steps.isGroupSelected(ProgramPreviewGroup.NEW) shouldBe true
                steps.select(doubtful, false)
                steps.selectedTitles shouldBe 9
                steps.goOn()
                until { steps.step == ProgramImportStep.RESULT }
            }
            server.sent<ImportProgramBody>(HttpMethod.Post, RUN).single().selection shouldBe
                ProgramSelection(deselected = setOf("doubtful"), groups = mapOf("NEW" to true))
        }

        test("a program that nothing was imported from is offered first") {
            val server = server(source)
            server.show { await ->
                await { it.sources != null }.onImport(null)
                await { it.steps != null }.steps.shouldNotBeNull().program shouldBe ImportProgram.SONARR
            }
        }

        test("shows are counted with their episodes") {
            val shows = ImportProgram.SONARR.units
            ProgramSource(source.id, ImportProgram.SONARR, "Sonarr", source.address, managedCount = 412).managingText() shouldBe
                "Sonarr takes care of 412 shows"
            null.keepsText("Sonarr", shows) shouldBe "Sonarr keeps taking care of these shows until you switch over."
            ProgramHandoverInfo(
                missingCount = 812,
                missingTitleCount = 64,
                missingBytes = 1_400_000_000_000,
                freeBytes = 3_200_000_000_000,
                goneCount = 9,
                upgradeCount = 1,
            ).run {
                missingText(shows) shouldBe "812 episodes of 64 shows are missing, about 1.4 TB. 3.2 TB is free."
                goneText(shows) shouldBe
                    "The files of 9 episodes weren't found. They count as deleted and aren't downloaded again."
                upgradeText(shows) shouldBe "1 episode could get a better file."
            }
            ProgramPreview("p", ImportProgram.SONARR, unknownSourceCount = 1240).unknownSourceText shouldBe
                "1,240 files without a known source. They aren't replaced automatically."
            val notes = (1..20).map { "Note $it" }
            ProgramPreviewItem("a", null, ProgramPreviewGroup.NEW, "Harbor", notes = notes, noteCount = 34).run {
                notesText shouldBe "34 episodes aren't clear"
                moreNotesText shouldBe "and 14 more"
            }
        }

        test("texts count one and several") {
            source.managingText() shouldBe "Radarr takes care of 20 movies"
            val handedOver = ProgramSource(source.id, source.program, "Radarr", source.address, handedOverAt = Clock.System.now())
            handedOver.managingText().shouldNotBeNull() shouldContain "AnyStream has taken care of its movies since today, "
            ProgramFolderSuggestion("/media/movies", LibraryId("m"), "Movies", 20, 20).run {
                text shouldBe "/media/movies (Movies)"
                foundText shouldBe "20 of 20 files found"
            }

            fun seeding(count: Int) =
                ProgramConnectionInfo(
                    "c",
                    ImportProgram.RADARR,
                    "Radarr",
                    seedingCount = count,
                    seedingBytes = 2_000_000_000,
                ).downloadsText()
            seeding(1) shouldBe listOf("1 torrent still seeds and stays in the download client (2.0 GB).")
            seeding(2) shouldBe listOf("2 torrents still seed and stay in the download client (2.0 GB).")
            seeding(0) shouldBe emptyList()
        }

        /** The server makes the [items] again with each choice. */
        fun FakeServer.answerSites(items: (sites: Map<Int, String>) -> List<ProgramPreviewItem>) {
            bodies[PREVIEW] = {
                val chosen = sent<PreviewProgramBody>(HttpMethod.Post, PREVIEW).lastOrNull()?.sites.orEmpty()
                json.encodeToString(ProgramPreview(id = "p", program = ImportProgram.PROWLARR, others = items(chosen)))
            }
        }

        fun site(
            id: Int,
            title: String,
            choices: List<ProgramSiteChoice>,
            chosen: String?,
        ) = ProgramPreviewItem(
            key = "site:$id",
            kind = ImportRecordKind.SITE,
            group = if (chosen == null) ProgramPreviewGroup.NOT_POSSIBLE else ProgramPreviewGroup.NEW,
            title = title,
            siteChoices = choices,
            chosenSite = chosen,
            siteId = id,
        )

        test("a site that could be several is chosen, and one that nobody knows is looked for in all of them") {
            val server = server()
            server.answer("/api/release-providers/catalog", FakeSites.catalog)
            val two = listOf(ProgramSiteChoice("twin-api", "Twin Harbor (API)"), ProgramSiteChoice("twin-html", "Twin Harbor (Pages)"))
            server.answerSites { sites ->
                listOf(
                    site(1, "Twin", two, sites[1]),
                    site(2, "Velvet", emptyList(), sites[2]),
                    site(3, "Nothing like it", emptyList(), sites[3]),
                )
            }
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview(ImportProgram.PROWLARR)
                val (twin, velvet, other) = steps.preview.shouldNotBeNull().others
                steps.canSelect(twin) shouldBe false
                steps.chooseSite(twin, "twin-html")
                until {
                    steps.canChoose && steps.preview
                        ?.others
                        ?.first()
                        ?.chosenSite == "twin-html"
                }
                steps.isSelected(steps.preview!!.others.first()) shouldBe true
                steps.lastSite shouldBe twin.key

                // It starts with its name, and also has those for adults.
                steps.searchSite(velvet)
                val search = steps.siteSearch.shouldNotBeNull()
                until { search.sites != null }
                search.text shouldBe "Velvet"
                search.sites.orEmpty().map { it.id } shouldContainExactly listOf("velvet")
                search.search("")
                search.sites.orEmpty().map { it.name } shouldContainExactly listOf(
                    "Amber Bay",
                    "Kindred",
                    "Nordzb",
                    "Plainfield",
                    "Tongari",
                    "Twin Harbor (API)",
                    "Twin Harbor (Pages of the site)",
                    "Velvet",
                )
                search.countText shouldBe "7 sites"
                steps.closeSiteSearch()
                steps.siteSearch.shouldBeNull()
                steps.searchSite(other)
                until { steps.siteSearch?.sites != null }
                steps.siteSearch?.text shouldBe ""
                steps.chooseSite(other, "bay")
                steps.siteSearch.shouldBeNull()
                until {
                    steps.canChoose && steps.preview
                        ?.others
                        ?.last()
                        ?.chosenSite == "bay"
                }
            }
            server.sent<PreviewProgramBody>(HttpMethod.Post, PREVIEW).map { it.sites } shouldContainExactly
                listOf(emptyMap(), mapOf(1 to "twin-html"), mapOf(1 to "twin-html", 3 to "bay"))
            server.count(HttpMethod.Get, "/api/release-providers/catalog") shouldBe 1
        }

        test("a choice that the server refuses is forgotten") {
            val server = server()
            server.answerSites { sites -> listOf(site(1, "Twin", listOf(ProgramSiteChoice("twin-api", "Twin Harbor")), sites[1])) }
            server.show { await ->
                await { it.sources != null }.onImport(null)
                val steps = await { it.steps != null }.steps.shouldNotBeNull()
                steps.toPreview(ImportProgram.PROWLARR)
                val item = steps.preview
                    .shouldNotBeNull()
                    .others
                    .single()
                server.statuses[PREVIEW] = HttpStatusCode.UnprocessableEntity
                server.bodies[PREVIEW] = { "One of the sites can't be added. Choose another one." }
                steps.chooseSite(item, "twin-api")
                until { steps.error != null && !steps.isBusy }
                steps.error shouldBe "One of the sites can't be added. Choose another one."
                steps.preview
                    ?.others
                    ?.single()
                    ?.key shouldBe item.key
                steps.previewAgain()
                until { !steps.isBusy }
            }
            server.sent<PreviewProgramBody>(HttpMethod.Post, PREVIEW).last().sites shouldBe emptyMap()
        }
    })
