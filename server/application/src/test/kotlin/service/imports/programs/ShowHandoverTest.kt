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

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.ContentAccess
import anystream.models.ImportSourceId
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.api.HandOverBody
import anystream.service.imports.ImportException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.LocalDate

private val FUTURE = LocalDate(2100, 1, 1)

class ShowHandoverTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        /**
         * Episode 1 has a file. 2 only has one in Sonarr, 3 was deleted there and 4 here. 5 is missing, it isn't certain which one 6 is,
         * and 7 hasn't aired yet.
         */
        suspend fun server(block: suspend ImportServer.(ImportSourceId) -> Unit) =
            ImportServer(db, fs).use { server ->
                with(server.prepare()) {
                    val episodes = season(1, 6) + FakeEpisode(1, 7, airsOn = FUTURE)
                    val id = addShow(1, episodes)
                    addEpisodeFile("/media/shows/Harbor/a.mkv", id, addedEpisode(1, 1, 1))
                    val show = FakeShow(
                        tvdbId = 1,
                        title = "Harbor",
                        episodes = episodes,
                        files = listOf(FakeFile(5, "/tv/Harbor/a.mkv"), FakeFile(6, "/tv/Harbor/b.mkv")),
                    ).change(1, 1) { it.copy(fileId = 5) }
                        .change(1, 2) { it.copy(fileId = 6) }
                        .change(1, 6) { it.copy(title = titleOf(9, 9), airsOn = null) }
                    sonarr.shows = listOf(show)
                    sonarr.events = listOf(FakeShowEvent(SHOW_FILE_DELETED, show.idOf(1, 3), reason = "Manual"))
                    importShows()
                    items.update(versionOfShow(1).id, addedEpisode(1, 1, 4)) { it.copy(fileState = WantedFileState.GONE) }
                    block(sources.findAll().single().id)
                }
            }

        suspend fun ImportServer.states() = (1..7).map { itemOf(1, 1, it).fileState }

        suspend fun ImportServer.reasons() = (1..7).map { itemOf(1, 1, it).suggestsBecause }

        val present = WantedFileState.UNKNOWN_SOURCE
        val none = WantedFileState.NONE
        val gone = WantedFileState.GONE
        val existing = SuggestReason.EXISTING

        test("only what airs from now on is downloaded, unless a person wants all") {
            server { id ->
                handover.find(id, ContentAccess.All).shouldNotBeNull().run {
                    managedCount shouldBe 1
                    // 5 and 6. The server doesn't download 2 and 3 again.
                    missingCount shouldBe 2
                    missingBytes shouldBe 2_000
                    goneCount shouldBe 3
                    hasRecentImport shouldBe true
                    isAnswering shouldBe true
                }
                shouldThrow<ImportException> { handover.handOver(id, HandOverBody()) }.message shouldContain
                    "so that episodes aren't downloaded twice"
                sources.findManaged(id).size shouldBe 1

                handover.handOver(id, HandOverBody(isTurnedOff = true)) shouldBe true
                sources.findManaged(id).shouldBeEmpty()
                states() shouldBe listOf(present, gone, gone, gone, none, none, none)
                reasons() shouldBe listOf(null, null, null, null, existing, existing, null)
                sources.find(id)?.handedOverAt shouldBe clock.now()

                handover.handBack(id) shouldBe true
                sources.findManaged(id).map { it.metadataId } shouldBe listOf(addedShow(1))
                sources.find(id)?.handedOverAt.shouldBeNull()
                // What is known to be deleted stays so.
                states() shouldBe listOf(present, gone, gone, gone, none, none, none)

                handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true)) shouldBe true
                states() shouldBe listOf(present, gone, gone, gone, none, none, none)
                reasons().toSet() shouldBe setOf(null)
                // It isn't searched, as it's off.
                ((1 to 6) in monitoredOf(1)) shouldBe false
            }
        }

        test("an old episode that came after the import is only suggested, whatever a person has chosen") {
            server { id ->
                addEpisodeMetadata(db, 1, listOf(FakeEpisode(1, 8)))
                handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true))
                itemOf(1, 1, 8).suggestsBecause shouldBe SuggestReason.ADDED_LATER
                itemOf(1, 1, 5).suggestsBecause.shouldBeNull()
            }
        }

        test("a deleted file with 100 episodes brings none of them back") {
            ImportServer(db, fs).use { server ->
                with(server.prepare()) {
                    val episodes = season(1, 100)
                    addShow(1, episodes)
                    sonarr.shows = listOf(
                        FakeShow(
                            tvdbId = 1,
                            title = "Harbor",
                            episodes = episodes.map { it.copy(fileId = 5) },
                            files = listOf(FakeFile(5, "/tv/Harbor/all.mkv")),
                        ),
                    )
                    importShows()
                    val id = sources.findAll().single().id
                    handover.find(id, ContentAccess.All).shouldNotBeNull().run {
                        goneCount shouldBe 100
                        missingCount shouldBe 0
                        missingBytes shouldBe 0
                    }
                    handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true))
                    (1..100).map { itemOf(1, 1, it).fileState }.toSet() shouldBe setOf(gone)
                }
            }
        }

        test("nothing is switched over while a disk isn't there or an episode isn't known") {
            server { id ->
                disconnected += "/media/shows"
                shouldThrow<ImportException> { handover.handOver(id, HandOverBody(isTurnedOff = true)) }.message shouldContain
                    "which episodes are missing"
                disconnected.clear()
                changes.onRefresh = { db.execute("DELETE FROM wanted_item WHERE metadata_id = ?", addedEpisode(1, 1, 5).value) }
                shouldThrow<ImportException> { handover.handOver(id, HandOverBody(isTurnedOff = true)) }.message shouldContain
                    "episodes aren't ready yet"
                sources.findManaged(id).size shouldBe 1
                itemOf(1, 1, 2).fileState shouldBe none
            }
        }

        test("Radarr keeps its movies when Sonarr is switched over") {
            server { id ->
                addMovie(1)
                radarr.movies = listOf(FakeMovie(1, "Movie 1"))
                importAll()
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                versionOf(1).managedBy.shouldNotBeNull()
                versionOfShow(1).managedBy.shouldBeNull()
            }
        }
    })
