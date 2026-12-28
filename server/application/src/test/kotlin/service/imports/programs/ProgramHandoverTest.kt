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

import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createWantedVersion
import anystream.db.replaceTitleSearch
import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.records.TitleReleaseDateRecord
import anystream.models.ContentAccess
import anystream.models.ImportSourceId
import anystream.models.ReleaseDateType
import anystream.models.ReleaseDateType.CINEMA
import anystream.models.ReleaseDateType.DIGITAL
import anystream.models.SuggestReason
import anystream.models.TitleAvailability
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedFileState
import anystream.models.api.HandOverBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramSelection
import anystream.service.imports.ImportException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.DSLContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** The number of the event in Radarr. */
private const val MOVIE_FILE_DELETED = 6

private suspend fun MetadataDao.setFirstDate(
    db: DSLContext,
    tmdbId: Int,
    date: Instant,
) {
    val movie = find(addedMovie(tmdbId)).shouldNotBeNull()
    db.executeUpdate(MetadataRecord(movie.copy(firstAvailableAt = date)))
}

/** @param dates from now on. */
private suspend fun ImportServer.setDates(
    tmdbId: Int,
    dates: List<Pair<ReleaseDateType, Duration>>,
) {
    val id = addedMovie(tmdbId)
    db.transaction { tx -> tx.dsl().replaceTitleSearch(TitleSearchInfoRow(id, datesLoadedAt = clock.now()), emptyList()) }
    for ((type, distance) in dates) {
        val date = (clock.now() + distance).toLocalDateTime(TimeZone.UTC).date
        db.executeInsert(TitleReleaseDateRecord(TitleReleaseDateRow(id, type, "", date)))
    }
}

private suspend fun ImportServer.reasonOf(tmdbId: Int) = items.findAll(listOf(addedMovie(tmdbId))).single().suggestsBecause

class ProgramHandoverTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        /** Movie 1 has a file, 2 is missing, 3 was deleted here and 4 isn't available yet. */
        suspend fun server(block: suspend ImportServer.(ImportSourceId) -> Unit) =
            ImportServer(db, fs).use { server ->
                with(server.prepare()) {
                    repeat(4) { addMovie(it + 1) }
                    addFile("/media/movies/Movie 1/a.mkv", addedMovie(1))
                    radarr.movies = listOf(
                        FakeMovie(1, "Movie 1", file = FakeFile(1, "/movies/Movie 1/a.mkv")),
                        FakeMovie(2, "Movie 2"),
                        FakeMovie(3, "Movie 3", file = FakeFile(3, "/movies/Movie 3/a.mkv")),
                        FakeMovie(4, "Movie 4"),
                    )
                    importAll()
                    val later = versionOf(4)
                    items.update(later.id, later.metadataId) { it.copy(availableAt = clock.now() + 30.days) }
                    val present = versionOf(1)
                    items.update(present.id, present.metadataId) { it.copy(fileState = WantedFileState.UNKNOWN_SOURCE) }
                    block(sources.findAll().single().id)
                }
            }

        suspend fun ImportServer.reasons() = (1..4).map { reasonOf(it) }

        test("only what comes from now on is downloaded, unless a person wants all") {
            server { id ->
                radarr.isRunning = false
                handover.find(id, ContentAccess.All).shouldNotBeNull().run {
                    managedCount shouldBe 4
                    // Movie 3 counts as deleted and isn't downloaded.
                    missingCount shouldBe 3
                    missingTitleCount shouldBe 2
                    goneCount shouldBe 1
                    freeBytes shouldBe 10_000
                    hasRecentImport shouldBe true
                    isAnswering shouldBe false
                }
                handover.handOver(id, HandOverBody()) shouldBe true
                sources.findManaged(id).shouldBeEmpty()
                reasons() shouldBe listOf(null, SuggestReason.EXISTING, null, null)
                (1..4).map { fileStateOf(it) } shouldBe
                    listOf(WantedFileState.UNKNOWN_SOURCE, WantedFileState.NONE, WantedFileState.GONE, WantedFileState.NONE)
                imports.findSources().sources.single().run {
                    managedCount shouldBe 0
                    handedOverAt shouldBe clock.now()
                }

                handover.handBack(id) shouldBe true
                sources.findManaged(id).size shouldBe 4
                handover.find(id, ContentAccess.All).shouldNotBeNull().run {
                    missingCount shouldBe 3
                    goneCount shouldBe 1
                }
                handover.handOver(id, HandOverBody(includesMissing = true)) shouldBe true
                reasons() shouldBe listOf(null, null, null, null)
                fileStateOf(3) shouldBe WantedFileState.GONE
            }
        }

        test("Radarr must be turned off and imported a short time ago") {
            server { id ->
                shouldThrow<ImportException> { handover.handOver(id, HandOverBody()) }.message shouldContain "Turn off Movies"
                handover.find(id, ContentAccess.All)?.isAnswering shouldBe true
                clock.advance(25.hours)
                shouldThrow<ImportException> { handover.handOver(id, HandOverBody(isTurnedOff = true)) }.message shouldContain
                    "Import once more"
                handover.find(id, ContentAccess.All)?.hasRecentImport shouldBe false
                sources.findManaged(id).size shouldBe 4
                importAll()
                handover.handOver(id, HandOverBody(isTurnedOff = true)) shouldBe true
            }
        }

        test("a file that Radarr has replaced in the meantime isn't gone") {
            server { id ->
                db.execute("DELETE FROM media_link WHERE file_path LIKE '%Movie 1%'")
                addFile("/media/movies/Movie 1/better.mkv", addedMovie(1), size = 5_000)
                radarr.movies = radarr.movies.map { movie ->
                    if (movie.tmdbId == 1) movie.copy(file = FakeFile(9, "/movies/Movie 1/better.mkv", 5_000)) else movie
                }
                importAll()
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                fileStateOf(1) shouldBe WantedFileState.UNKNOWN_SOURCE
                fileStateOf(3) shouldBe WantedFileState.GONE
            }
        }

        test("a file that was deleted here and in Radarr doesn't come back") {
            server { id ->
                val version = versionOf(1)
                items.update(version.id, version.metadataId) { it.copy(fileState = WantedFileState.GONE) }
                radarr.movies = radarr.movies.map { if (it.tmdbId == 1) it.copy(file = null) else it }
                importAll()
                handover.find(id, ContentAccess.All)?.goneCount shouldBe 2
                handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true))
                fileStateOf(1) shouldBe WantedFileState.GONE
                fileStateOf(2) shouldBe WantedFileState.NONE
            }
        }

        test("a movie whose file was only deleted in Radarr isn't downloaded again") {
            server { id ->
                for (movie in listOf(5, 6, 7)) addMovie(movie)
                radarr.movies += (5..7).map { FakeMovie(it, "Movie $it") }
                radarr.events = listOf(
                    FakeEvent(MOVIE_FILE_DELETED, 1005, reason = "Manual"),
                    // A better file replaces it, and that was the end of the other one.
                    FakeEvent(MOVIE_FILE_DELETED, 1006, reason = "Upgrade"),
                    FakeEvent(MOVIE_FILE_DELETED, 1007, reason = "MissingFromDisk"),
                )
                importAll()
                // It stays known when Radarr cleans its history.
                radarr.events = emptyList()
                importAll()
                handover.find(id, ContentAccess.All)?.goneCount shouldBe 3
                handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true))
                (5..7).map { fileStateOf(it) } shouldBe listOf(WantedFileState.GONE, WantedFileState.NONE, WantedFileState.GONE)
            }
        }

        test("after switching over, a person has to select what Radarr has changed") {
            server { id ->
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                radarr.movies = radarr.movies.map { if (it.tmdbId == 2) it.copy(isMonitored = false) else it }
                val changed = preview().titleCounts.single { it.group == ProgramPreviewGroup.CHANGED }
                changed.count shouldBe 1
                changed.preselectedCount shouldBe 0
                store()
                versionOf(2).isMonitored shouldBe true
                preview()
                store(ProgramSelection(selected = setOf("movie:2")))
                versionOf(2).isMonitored shouldBe false
                versionOf(2).managedBy.shouldBeNull()
            }
        }

        test("nothing is switched over or counts as deleted while a disk isn't there") {
            server { id ->
                libraries.insertDirectory(null, libraryId, "/media/more")
                disconnected += "/media/more"
                for (includesMissing in listOf(false, true)) {
                    shouldThrow<ImportException> { handover.handOver(id, HandOverBody(includesMissing, isTurnedOff = true)) }
                        .message shouldContain "Connect the disk of"
                }
                fileStateOf(3) shouldBe WantedFileState.NONE
                reasons() shouldBe listOf(null, null, null, null)
                sources.findManaged(id).size shouldBe 4
                sources.find(id)?.handedOverAt.shouldBeNull()

                disconnected.clear()
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                fileStateOf(3) shouldBe WantedFileState.GONE
                reasons() shouldBe listOf(null, SuggestReason.EXISTING, null, null)
            }
        }

        test("a movie that is out isn't new when its release dates are loaded later") {
            server { id ->
                val dates = TitleSearchInfoRow(addedMovie(2), datesLoadedAt = clock.now())
                db.transaction { tx -> tx.dsl().replaceTitleSearch(dates, emptyList()) }
                for (movie in listOf(2, 4)) {
                    metadata.setFirstDate(db, movie, clock.now() - 240.days)
                    val version = versionOf(movie)
                    items.update(version.id, version.metadataId) { it.copy(availableAt = clock.now() + 125.days) }
                }
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                // The dates of movie 2 are known.
                reasons() shouldBe listOf(null, null, null, SuggestReason.EXISTING)
                handover.handBack(id)
                handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true))
                reasons() shouldBe listOf(null, null, null, null)
            }
        }

        test("a movie that isn't out yet is still downloaded later") {
            server { id ->
                metadata.setFirstDate(db, 4, clock.now() + 20.days)
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                reasons()[3].shouldBeNull()
            }
        }

        test("a version without a file is missing, also when another one has a file") {
            server { id ->
                val version = versionOf(1)
                wanted.addVersion(
                    wanted.find(addedMovie(1)).shouldNotBeNull().title,
                    createWantedVersion(addedMovie(1), libraryId, index = 2),
                )
                // The file belongs to the other version by now.
                items.update(version.id, version.metadataId) { it.copy(fileState = WantedFileState.NONE) }
                db.execute("DELETE FROM import_record WHERE kind = 'FILE'")
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                items.find(version.id, version.metadataId)?.suggestsBecause shouldBe SuggestReason.EXISTING
            }
        }

        test("nothing is switched over when something about a movie isn't known") {
            server { id ->
                changes.onRefresh = { db.execute("DELETE FROM wanted_item WHERE metadata_id = 'movie-2'") }
                shouldThrow<ImportException> { handover.handOver(id, HandOverBody(isTurnedOff = true)) }.message shouldContain
                    "aren't ready yet"
                sources.findManaged(id).size shouldBe 4
            }
        }

        test("no import starts while movies are switched over") {
            server { id ->
                preview()
                val previewId = imports.findPreview().shouldNotBeNull().id
                val tried = mutableListOf<Boolean>()
                changes.onRefresh = {
                    tried += imports.startImport(ImportProgramBody(previewId), userId)
                    shouldThrow<ImportException> { imports.delete(id) }.message shouldContain "still being changed"
                    shouldThrow<ImportException> { handover.handBack(id) }.message shouldContain "still being changed"
                }
                handover.handOver(id, HandOverBody(isTurnedOff = true)) shouldBe true
                tried shouldBe listOf(false, false)
                changes.onRefresh = {}
                sources.findManaged(id).shouldBeEmpty()
                store().problem.shouldBeNull()
            }
        }

        test("nothing is switched over during an import") {
            server { id ->
                addMovie(5)
                radarr.movies += FakeMovie(5, "Movie 5")
                val messages = mutableListOf<String>()
                changes.onRefresh = {
                    messages += shouldThrow<ImportException> { handover.handOver(id, HandOverBody(isTurnedOff = true)) }.message
                }
                importAll()
                messages.single() shouldContain "Wait until the import is done"
                sources.findManaged(id).size shouldBe 5
            }
        }

        test("an import is as old as what was read from Radarr") {
            server { id ->
                preview()
                clock.advance(23.hours)
                store().problem.shouldBeNull()
                imports
                    .findSources()
                    .sources
                    .single()
                    .wasInterrupted shouldBe false
                handover.find(id, ContentAccess.All)?.hasRecentImport shouldBe true
                clock.advance(2.hours)
                shouldThrow<ImportException> { handover.handOver(id, HandOverBody(isTurnedOff = true)) }.message shouldContain
                    "Import once more"

                preview()
                val previewId = imports.findPreview().shouldNotBeNull().id
                clock.advance(25.hours)
                imports.findPreview().shouldBeNull()
                imports.findPreviewTitles(null, null, null).shouldBeNull()
                imports.startImport(ImportProgramBody(previewId), userId) shouldBe false
            }
        }

        test("a program can only be forgotten when it doesn't take care of movies") {
            server { id ->
                shouldThrow<ImportException> { imports.delete(id) }.message shouldContain "still takes care"
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                imports.delete(id) shouldBe true
                imports.delete(id) shouldBe false
                versionOf(1).isMonitored shouldBe true
                imports.findProblems(id).shouldBeNull()
                handover.find(id, ContentAccess.All).shouldBeNull()
                handover.handBack(id) shouldBe false
            }
        }

        test("a new movie after switching over can be switched over again") {
            server { id ->
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                addMovie(5)
                radarr.movies += FakeMovie(5, "Movie 5")
                importAll()
                sources.findManaged(id).map { it.metadataId } shouldBe listOf(addedMovie(5))
                sources.find(id)?.handedOverAt.shouldBeNull()
            }
        }

        for (rule in listOf("announced", "tba")) {
            test("movies that are searched at any time are only suggested unless their release is still ahead: $rule") {
                ImportServer(db, fs).use { server ->
                    with(server.prepare()) {
                        val dates = mapOf(
                            1 to listOf(CINEMA to 180.days, DIGITAL to 270.days),
                            2 to listOf(CINEMA to -(10.days), DIGITAL to 80.days),
                            3 to listOf(DIGITAL to -(30.days)),
                            4 to emptyList(),
                        )
                        for ((id, dated) in dates) {
                            addMovie(id)
                            setDates(id, dated)
                        }
                        radarr.movies = dates.keys.map { FakeMovie(it, "Movie $it", availability = rule) }
                        importAll()
                        handover.handOver(sources.findAll().single().id, HandOverBody(isTurnedOff = true)) shouldBe true
                        val old = SuggestReason.EXISTING
                        reasons() shouldBe listOf(null, old, old, old)
                    }
                }
            }
        }

        /** Movies with their dates, which are off when they're switched over, and what happens when [change] is selected afterwards. */
        suspend fun changedLater(
            dates: Map<Int, List<Pair<ReleaseDateType, Duration>>>,
            rule: String = "released",
            change: (FakeMovie) -> FakeMovie,
            block: suspend ImportServer.() -> Unit,
        ) = ImportServer(db, fs).use { server ->
            with(server.prepare()) {
                for ((id, dated) in dates) {
                    addMovie(id)
                    setDates(id, dated)
                }
                radarr.movies = dates.keys.map { FakeMovie(it, "Movie $it", availability = rule) }
                importAll()
                radarr.movies = radarr.movies.map { it.copy(isMonitored = false) }
                importAll()
                handover.handOver(sources.findAll().single().id, HandOverBody(includesMissing = true, isTurnedOff = true)) shouldBe true
                radarr.movies = radarr.movies.map(change)
                preview()
                store(ProgramSelection(selected = dates.keys.mapTo(mutableSetOf()) { "movie:$it" }))
                for (id in dates.keys) {
                    versionOf(id).isMonitored shouldBe true
                    versionOf(id).managedBy.shouldBeNull()
                }
                block()
            }
        }

        test("an old movie that is turned on in Radarr after switching over is only suggested") {
            changedLater(
                dates = mapOf(1 to listOf(DIGITAL to -(30.days)), 2 to listOf(DIGITAL to 30.days), 3 to listOf(CINEMA to -(10.days))),
                change = { it.copy(isMonitored = true) },
            ) {
                // The others are downloaded once they are out.
                (1..3).map { reasonOf(it) } shouldBe listOf(SuggestReason.EXISTING, null, null)
            }
        }

        test("the availability that Radarr changes at the same time decides whether a movie is old") {
            val dates = mapOf(1 to listOf(CINEMA to -(10.days), DIGITAL to 30.days), 2 to listOf(CINEMA to 10.days, DIGITAL to 60.days))
            changedLater(dates, change = { it.copy(isMonitored = true, availability = "inCinemas") }) {
                (1..2).map { reasonOf(it) } shouldBe listOf(SuggestReason.EXISTING, null)
            }
        }

        test("a movie that was out until Radarr has changed its availability isn't old") {
            val dates = mapOf(1 to listOf(CINEMA to -(10.days), DIGITAL to 30.days))
            changedLater(dates, rule = "inCinemas", change = { it.copy(isMonitored = true, availability = "released") }) {
                reasonOf(1).shouldBeNull()
            }
        }

        for (rule in listOf("announced", "tba")) {
            test("a movie that is searched at any time is only suggested unless its release is still ahead: $rule") {
                val dates = mapOf(
                    1 to listOf(CINEMA to 180.days, DIGITAL to 270.days),
                    2 to listOf(CINEMA to -(10.days), DIGITAL to 80.days),
                    3 to listOf(DIGITAL to -(30.days)),
                    // It would be downloaded right away.
                    4 to emptyList(),
                )
                changedLater(dates, rule, change = { it.copy(isMonitored = true) }) {
                    val old = SuggestReason.EXISTING
                    (1..4).map { reasonOf(it) } shouldBe listOf(null, old, old, old)
                }
            }
        }

        test("an old movie whose dates weren't loaded yet is only suggested when it's turned on") {
            server { id ->
                radarr.movies = radarr.movies.map { it.copy(isMonitored = false) }
                importAll()
                metadata.setFirstDate(db, 2, clock.now() - 40.days)
                metadata.setFirstDate(db, 4, clock.now() + 40.days)
                handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true))
                radarr.movies = radarr.movies.map { it.copy(isMonitored = true) }
                val counts = preview().titleCounts.single { it.group == ProgramPreviewGroup.CHANGED }
                counts.preselectedCount shouldBe 0
                store()
                versionOf(2).isMonitored shouldBe false
                reasons() shouldBe listOf(null, null, null, null)

                preview()
                store(ProgramSelection(selected = (1..4).mapTo(mutableSetOf()) { "movie:$it" }))
                (1..4).map { versionOf(it).isMonitored }.toSet() shouldBe setOf(true)
                // Movie 1 has a file and 3 was deleted.
                reasons() shouldBe listOf(null, SuggestReason.EXISTING, null, null)
                fileStateOf(3) shouldBe WantedFileState.GONE
            }
        }

        test("a movie that was on when it was switched over is still searched after another change") {
            server { id ->
                metadata.setFirstDate(db, 2, clock.now() - 40.days)
                handover.handOver(id, HandOverBody(includesMissing = true, isTurnedOff = true))
                radarr.movies = radarr.movies.map { if (it.tmdbId == 2) it.copy(availability = "inCinemas") else it }
                preview()
                store(ProgramSelection(selected = setOf("movie:2")))
                wanted.find(addedMovie(2))?.title?.availability shouldBe TitleAvailability.CINEMA
                reasons()[1].shouldBeNull()
            }
        }

        test("Radarr can turn on its own movies without a trace") {
            server { id ->
                metadata.setFirstDate(db, 2, clock.now() - 40.days)
                radarr.movies = radarr.movies.map { it.copy(isMonitored = false) }
                importAll()
                radarr.movies = radarr.movies.map { it.copy(isMonitored = true) }
                importAll()
                versionOf(2).run {
                    isMonitored shouldBe true
                    managedBy shouldBe id
                }
                reasons() shouldBe listOf(null, null, null, null)
            }
        }
    })
