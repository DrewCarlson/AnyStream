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
package anystream.service.imports.programs

import anystream.db.MonitoringChange
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.ImportRecordKind
import anystream.models.MonitoredEpisodeRow
import anystream.models.SuggestReason
import anystream.models.api.HandOverBody
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramSelection
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private val EPISODES = season(1, 4)

class RepeatedShowImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        /** Enough shows that one of them can be missing. */
        suspend fun server(block: suspend ImportServer.() -> Unit) =
            ImportServer(db, fs).use { server ->
                with(server.prepare()) {
                    (1..12).forEach { addShow(it, EPISODES) }
                    addEpisodeFile("/media/shows/Show 1/a.mkv", addedShow(1), addedEpisode(1, 1, 1))
                    sonarr.profiles[2] = listOf(3)
                    sonarr.shows = (1..12).map { FakeShow(it, "Show $it", EPISODES) }
                    change(1) { show ->
                        show.copy(files = listOf(FakeFile(5, "/tv/Show 1/a.mkv"))).change(1, 1) { it.copy(fileId = 5) }
                    }
                    importShows()
                    block()
                }
            }

        test("nothing is written when nothing has changed") {
            server {
                change(3) { show -> show.change(1, 2) { it.copy(isMonitored = false) } }
                sonarr.blocked = listOf(1 to 2001)
                importShows()
                val before = db.dump()
                val importedAt = sources.findAll().single().importedAt
                clock.advance(1.hours)
                previewShows()
                previewItems().map { it.group }.toSet() shouldBe setOf(ProgramPreviewGroup.UNCHANGED)
                store(ProgramSelection(groups = ProgramPreviewGroup.entries.associate { it.name to true })).run {
                    counts.shouldBeEmpty()
                    skippedCount shouldBe 0
                }
                db.dump() shouldBe before
                sources.findAll().single().importedAt shouldNotBe importedAt
            }
        }

        test("what only Sonarr has changed is taken over") {
            server {
                change(2) { show ->
                    show
                        .copy(isMonitored = false, profileId = 2, path = "/tv/New", type = "daily")
                        .change(1, 2) { it.copy(isMonitored = false) }
                }
                previewShows()
                previewShow(2).run {
                    group shouldBe ProgramPreviewGroup.CHANGED
                    isPreselected.shouldBeNull()
                    values.map { Triple(it.name, it.value, it.present) } shouldBe listOf(
                        Triple("Monitored", "No", "Yes"),
                        Triple("Quality profile", "Profile 2", "Profile 1"),
                        Triple("Numbering", "Daily", "Standard"),
                        Triple("Folder", "New", "Show 2"),
                        Triple("Monitored episodes", "3 of 4", "4 of 4"),
                    )
                }
                previewShow(3).group shouldBe ProgramPreviewGroup.UNCHANGED
                store()
                versionOfShow(2).run {
                    isMonitored shouldBe false
                    folder shouldBe "New"
                    qualityProfileId shouldBe profiles.findAll().single { it.name == "Profile 2" }.id
                }
                monitoredOf(2) shouldBe setOf(1 to 1, 1 to 3, 1 to 4)
            }
        }

        test("what a person has chosen for an episode stays, and other changes are still taken over") {
            server {
                val off = MonitoredEpisodeRow(addedEpisode(2, 1, 1), addedShow(2), false, clock.now(), userId)
                choices.change(addedShow(2), MonitoringChange(episodes = listOf(off)))
                previewShows()
                previewShow(2).run {
                    group shouldBe ProgramPreviewGroup.UNCHANGED
                    notes shouldBe listOf("1 choice stays as it was set in AnyStream.")
                }
                store()
                change(2) { show -> show.change(1, 3) { it.copy(isMonitored = false) } }
                previewShows()
                previewShow(2).group shouldBe ProgramPreviewGroup.CHANGED
                store()
                monitoredOf(2) shouldBe setOf(1 to 2, 1 to 4)
                choices.find(addedShow(2)).episodes shouldContain off
            }
        }

        test("an episode that wasn't certain is monitored once it is") {
            server {
                change(2) { show -> show.change(1, 4) { it.copy(title = titleOf(9, 9), airsOn = null) } }
                wanted.delete(addedShow(2))
                importShows(ProgramSelection(selected = setOf("show:2")))
                monitoredOf(2) shouldBe setOf(1 to 1, 1 to 2, 1 to 3)
                change(2) { it.copy(episodes = EPISODES) }
                previewShows()
                previewShow(2).group shouldBe ProgramPreviewGroup.CHANGED
                store()
                monitoredOf(2) shouldBe setOf(1 to 1, 1 to 2, 1 to 3, 1 to 4)
            }
        }

        test("new episodes on both sides are nothing to decide") {
            server {
                val new = season(2, 2)
                addEpisodeMetadata(db, 2, new)
                change(2) { it.copy(episodes = EPISODES + new) }
                previewShows()
                previewShow(2).group shouldBe ProgramPreviewGroup.UNCHANGED
                store()
                monitoredOf(2).size shouldBe 6
                previewShows()
                previewShow(2).group shouldBe ProgramPreviewGroup.UNCHANGED
            }
        }

        test("a better file replaces what was known of the old one") {
            server {
                val file = addEpisodeFile("/media/shows/Show 1/b.mkv", addedShow(1), addedEpisode(1, 1, 1), size = 2_000)
                change(1) { show ->
                    val new = FakeFile(6, "/tv/Show 1/b.mkv", 2_000, sceneName = "Show.1.S01E01.2160p.WEB-DL.x265-GROUP")
                    show.copy(files = listOf(new)).change(1, 1) { it.copy(fileId = 6) }
                }
                previewShows()
                previewShow(1).group shouldBe ProgramPreviewGroup.CHANGED
                store()
                releases.find(file)?.versionId shouldBe versionOfShow(1).id
                fileRecordsOf(1).getValue("1x1").id shouldBe 6
            }
        }

        test("monitoring only stops for a show that Sonarr doesn't have anymore when a person selects it") {
            server {
                sonarr.shows = sonarr.shows.filter { it.tvdbId != 2 }
                importShows()
                versionOfShow(2).isMonitored shouldBe true
                previewShows()
                previewShow(2).group shouldBe ProgramPreviewGroup.REMOVED_THERE
                store(ProgramSelection(selected = setOf("show:2")))
                versionOfShow(2).run {
                    isMonitored shouldBe false
                    managedBy.shouldBeNull()
                }
                monitoredOf(2).size shouldBe 4
                previewShows()
                previewItems().none { it.key == "show:2" } shouldBe true
            }
        }

        test("a show that was removed here only comes back when a person selects it") {
            server {
                wanted.delete(addedShow(2))
                importShows()
                wanted.find(addedShow(2)).shouldBeNull()
                previewShows()
                previewShow(2).group shouldBe ProgramPreviewGroup.REMOVED_HERE
                store(ProgramSelection(selected = setOf("show:2")))
                versionOfShow(2).isMonitored shouldBe true
                monitoredOf(2).size shouldBe 4
            }
        }

        test("after switching over, a person has to select what Sonarr has changed") {
            server {
                val id = sources.findAll().single().id
                handover.handOver(id, HandOverBody(isTurnedOff = true)) shouldBe true
                change(2) { show -> show.copy(path = "/tv/New").change(1, 1) { it.copy(isMonitored = false) } }
                val changed = previewShows().titleCounts.single { it.group == ProgramPreviewGroup.CHANGED }
                changed.count shouldBe 1
                changed.preselectedCount shouldBe 0
                previewShow(2).isPreselected shouldBe false
                store().countOf(ImportRecordKind.SHOW) shouldBe 0
                versionOfShow(2).folder shouldBe "Show 2"

                previewShows()
                store(ProgramSelection(selected = setOf("show:2")))
                versionOfShow(2).run {
                    folder shouldBe "New"
                    // The server still takes care of it.
                    managedBy.shouldBeNull()
                }
                monitoredOf(2) shouldBe setOf(1 to 2, 1 to 3, 1 to 4)
            }
        }

        test("after switching over, nothing old is searched because it was turned on in Sonarr") {
            server {
                change(2) { show -> show.change(1, 1) { it.copy(isMonitored = false) } }
                change(3) { it.copy(isMonitored = false) }
                importShows()
                handover.handOver(sources.findAll().single().id, HandOverBody(includesMissing = true, isTurnedOff = true)) shouldBe true
                // The server keeps this for each episode, the stand-in for it doesn't.
                items.update(versionOfShow(2).id, addedEpisode(2, 1, 1)) { it.copy(isMonitored = false) }
                items.update(versionOfShow(2).id, addedEpisode(2, 1, 2)) { it.copy(isMonitored = true) }
                change(2) { show -> show.change(1, 1) { it.copy(isMonitored = true) } }
                change(3) { it.copy(isMonitored = true) }
                previewShows()
                store(ProgramSelection(selected = setOf("show:2", "show:3")))
                versionOfShow(3).run {
                    isMonitored shouldBe true
                    managedBy.shouldBeNull()
                }
                itemOf(2, 1, 1).suggestsBecause shouldBe SuggestReason.EXISTING
                // The person wanted this one when switching over.
                itemOf(2, 1, 2).suggestsBecause.shouldBeNull()
                EPISODES.map { itemOf(3, it.season, it.number).suggestsBecause }.toSet() shouldBe setOf(SuggestReason.EXISTING)
            }
        }

        test("a season that a person has chosen in another order doesn't keep the one of Sonarr away") {
            server {
                val id = addedShow(2)
                db.execute("INSERT INTO monitored_season VALUES (?, 1, 'dvd', TRUE, '2026-01-01T00:00:00Z', 'admin')", id.value)
                change(2) { it.copy(monitorsNew = "none") }
                importShows()
                choices.find(id).seasons.associate { it.season to (it.episodeOrder to it.isMonitored) } shouldBe mapOf(1 to ("" to true))
            }
        }

        test("nothing can be imported before it's clear that it is the same Sonarr") {
            server {
                sonarr.shows = sonarr.shows.map { it.copy(id = it.id + 5000, files = emptyList(), episodes = EPISODES) }
                previewShows().run {
                    asksIfSame shouldBe true
                    warnings shouldBe listOf("Many shows are different from the last import.")
                }
                previewShows(isSame = false).problem shouldBe ONLY_ONE_SONARR
                previewShows(isSame = true).run {
                    asksIfSame shouldBe false
                    problem.shouldBeNull()
                }
                store().problem.shouldBeNull()
                previewShows().asksIfSame shouldBe false
            }
        }

        test("a cancelled import can be started again") {
            server {
                (13..60).forEach { addShow(it, EPISODES) }
                sonarr.shows += (13..60).map { FakeShow(it, "Show $it", EPISODES) }
                clock.advance(1.minutes)
                previewShows()
                changes.onRefresh = { imports.cancel() }
                store().isCancelled shouldBe true
                val source = sources.findAll().single()
                (sources.findManaged(source.id).size < 60) shouldBe true
                imports
                    .findSources()
                    .sources
                    .single()
                    .wasInterrupted shouldBe true
                changes.onRefresh = {}
                importShows().isCancelled shouldBe false
                sources.findManaged(source.id).size shouldBe 60
                imports
                    .findProblems(source.id)
                    ?.problems
                    .shouldNotBeNull()
                    .shouldBeEmpty()
            }
        }
    })

private fun ImportServer.change(
    tvdbId: Int,
    change: (FakeShow) -> FakeShow,
) {
    sonarr.shows = sonarr.shows.map { if (it.tvdbId == tvdbId) change(it) else it }
}
