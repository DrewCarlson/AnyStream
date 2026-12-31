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
package anystream.acquisition.wanted

import anystream.acquisition.AcquisitionException
import anystream.acquisition.automation.AutomationFixture
import anystream.acquisition.automation.RIVER
import anystream.acquisition.automation.RIVER_1080
import anystream.acquisition.automation.RIVER_720
import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.ShowSimulation
import anystream.acquisition.automation.SiteRequestKind
import anystream.acquisition.automation.TimelineSite
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.tracking.Requester
import anystream.db.ImportSourceDao
import anystream.db.LibraryImportDao
import anystream.db.SettingsDao
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.db.replaceReleaseDates
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.ReleaseDateType
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.TitleReleaseDateRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.WantedKey
import anystream.settings.ServerSettings
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.moveTo
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class WantedDownloadsTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun AutomationFixture.readFeed() {
            clock.advance(15.minutes)
            feeds.run()
        }

        suspend fun AutomationFixture.storedId(version: WantedVersionRow): ReleaseSearchId = findStored(version).shouldNotBeNull().id

        suspend fun AutomationFixture.cancel(download: AcquisitionRow) {
            tracking.states
                .move(download.id, download.state, AcquisitionState.CANCELLED) { it.copy(finishedAt = now) }
                .shouldNotBeNull()
        }

        /** With a suggestion that has these releases. */
        suspend fun AutomationFixture.suggest(vararg titles: String): Pair<WantedVersionRow, TimelineSite> {
            val site = addSite()
            val version = addMovie()
            titles.forEachIndexed { index, title -> site.publish(title, index + 1) }
            feeds.run()
            findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.SUGGESTED
            return version to site
        }

        test("a movie is only downloaded when it's allowed, and suggested otherwise") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version, site) = suggest(RIVER_720, RIVER_1080)
                findStoredTitles(version) shouldBe listOf(RIVER_1080, RIVER_720)
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                findDownloads().shouldBeEmpty()
            }
        }

        test("a suggestion becomes a download only when somebody wants the missing movies as well") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version) = suggest(RIVER_1080)
                automation.setMode(AutomationMode.ON, includesMissing = true)
                downloads.run()
                findDownloaded() shouldBe listOf(RIVER_1080)
                findStored(version).shouldBeNull()
            }
        }

        test("only as many as are allowed start at once") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                repeat(8) {
                    addMovie("new$it", "New Movie $it")
                    site.publish("New.Movie.$it.2026.1080p.WEB-DL.x264-GROUP", it + 1)
                }
                feeds.run()
                findDownloads() shouldHaveSize ServerSettings.AutomaticDownloadsAtOnce.default
                advance(1.hours)
                findDownloads() shouldHaveSize 5
                fail(findDownloads().first(), AcquisitionReason.WRONG_QUALITY)
                advance(1.hours)
                findDownloads() shouldHaveSize 6
            }
        }

        test("releases that wait longer than a day are searched again") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val old = List(3) { addMovie("old$it", "Old Movie $it", availableAt = START_OF_DAY - 100.days) }
                old.forEach { version -> itemDao.update(version.id, version.metadataId) { it.copy(nextSearchAt = now + 20.days) } }
                repeat(3) { site.publish("Old.Movie.$it.2026.1080p.WEB-DL.x264-GROUP", it + 1) }
                feeds.run()
                findDownloads() shouldHaveSize 2
                val waiting = old.single { findStored(it) != null }
                findStored(waiting)?.purpose shouldBe StoredSearchPurpose.WAITING
                automation.pause(null, null)
                clock.advance(25.hours)
                automation.resume()
                downloads.run()
                findDownloads() shouldHaveSize 2
                item(waiting).nextSearchAt shouldBe now
            }
        }

        test("a movie whose download somebody has cancelled is only suggested") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                feeds.run()
                cancel(findDownloads().single())
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-OTHER", 2)
                readFeed()
                findDownloads() shouldHaveSize 1
                item(version).suggestsBecause shouldBe SuggestReason.CANCELLED
                findStored(version)?.purpose shouldBe StoredSearchPurpose.SUGGESTED
            }
        }

        test("after ten bad downloads, a movie is only suggested") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                repeat(10) {
                    site.publish("Quiet.River.2026.1080p.WEB-DL.x264-GROUP$it", it + 1)
                    readFeed()
                    fail(findDownloads().last(), AcquisitionReason.WRONG_QUALITY)
                    clock.advance(1.days)
                }
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-LAST", 11)
                readFeed()
                findDownloads() shouldHaveSize 10
                item(version).suggestsBecause shouldBe SuggestReason.TOO_MANY_ATTEMPTS
                findStoredTitles(version) shouldBe listOf("Quiet.River.2026.1080p.WEB-DL.x264-LAST")
            }
        }

        test("only the release that is shown can be accepted") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version) = suggest(RIVER_720, RIVER_1080)
                val id = storedId(version)
                downloads.accept(id, tracking.everybody)
                val download = findDownloads().single()
                download.releaseTitle shouldBe RIVER_1080
                download.chosenBy shouldBe ChosenBy.SEARCH_NOW
                findStored(version).shouldBeNull()
                shouldThrow<AcquisitionException> { downloads.accept(id, tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.SEARCH_NOT_FOUND
            }
        }

        test("a suggestion tells everything about its release, and nothing is asked or changed for that") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version, site) = suggest(RIVER_720, RIVER_1080)
                val id = storedId(version)
                val release = downloads.findSuggestion(id, tracking.everybody)
                release.title shouldBe RIVER_1080
                release.canDownload shouldBe true
                release.isSuitable shouldBe true
                release.locations shouldHaveSize 1
                release.items shouldBe listOf(version.metadataId)
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                storedId(version) shouldBe id
                downloads.reject(id, tracking.everybody)
                shouldThrow<AcquisitionException> { downloads.findSuggestion(id, tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.SEARCH_NOT_FOUND
                downloads.findSuggestion(storedId(version), tracking.everybody).title shouldBe RIVER_720
            }
        }

        test("a suggestion stays when its site doesn't answer") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version, site) = suggest(RIVER_1080)
                site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER
                shouldThrow<AcquisitionException> { downloads.accept(storedId(version), tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.RELEASE_NOT_LOADED
                findStoredTitles(version) shouldBe listOf(RIVER_1080)
                findDownloads().shouldBeEmpty()
            }
        }

        test("a rejected release never comes again, and the next one takes its place") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version, site) = suggest(RIVER_720, RIVER_1080)
                val id = storedId(version)
                downloads.reject(id, tracking.everybody)
                findStoredTitles(version) shouldBe listOf(RIVER_720)
                storedId(version) shouldNotBe id
                // From a click on the page as it was before.
                shouldThrow<AcquisitionException> { downloads.reject(id, tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.SEARCH_NOT_FOUND
                downloads.reject(storedId(version), tracking.everybody)
                findStored(version).shouldBeNull()
                db.execute("DELETE FROM release_feed")
                readFeed()
                findStored(version).shouldBeNull()
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
            }
        }

        test("nobody can decide about a movie that they can't see") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version) = suggest(RIVER_1080)
                val limited = Requester(userId = null, access = ContentAccess(libraryIds = emptySet()))
                val id = storedId(version)
                shouldThrow<AcquisitionException> { downloads.findSuggestion(id, limited) }.problem shouldBe
                    AcquisitionProblem.SEARCH_NOT_FOUND
                shouldThrow<AcquisitionException> { downloads.accept(id, limited) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
                shouldThrow<AcquisitionException> { downloads.reject(id, limited) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
                storedId(version) shouldBe id
                findDownloads().shouldBeEmpty()
            }
        }

        test("a movie that another program manages is never downloaded, also when that begins while a release waits") {
            AutomationFixture(db).setUp().run {
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                val site = addSite()
                val old = List(3) { addMovie("old$it", "Old Movie $it", availableAt = START_OF_DAY - 100.days) }
                repeat(3) { site.publish("Old.Movie.$it.2026.1080p.WEB-DL.x264-GROUP", it + 1) }
                feeds.run()
                val waiting = old.single { findStored(it) != null }
                db.execute("UPDATE wanted_version SET managed_by = ? WHERE id = ?", source.id.value, waiting.id.value)
                clock.advance(2.hours)
                downloads.run()
                findDownloads() shouldHaveSize 2
                findStored(waiting)?.purpose shouldBe StoredSearchPurpose.SUGGESTED
            }
        }

        test("suggestions disappear after two weeks, or when the movie has its file") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version, site) = suggest(RIVER_1080)
                clock.advance(13.days)
                downloads.check()
                findStored(version).shouldNotBeNull()
                clock.advance(1.days)
                downloads.check()
                findStored(version).shouldBeNull()

                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-OTHER", 2)
                readFeed()
                findStored(version).shouldNotBeNull()
                addForeignFile(version, RIVER_1080)
                downloads.check(setOf(version.metadataId))
                findStored(version).shouldBeNull()
            }
        }

        test("a movie that isn't monitored anymore loses what waits for it") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val old = List(3) { addMovie("old$it", "Old Movie $it", availableAt = START_OF_DAY - 100.days) }
                repeat(3) { site.publish("Old.Movie.$it.2026.1080p.WEB-DL.x264-GROUP", it + 1) }
                feeds.run()
                val waiting = old.single { findStored(it) != null }
                db.execute("UPDATE wanted_version SET is_monitored = 0 WHERE id = ?", waiting.id.value)
                clock.advance(2.hours)
                downloads.run()
                findStored(waiting).shouldBeNull()
                findDownloads() shouldHaveSize 2
            }
        }

        test("nothing is downloaded twice when the server stops while a release is loaded") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                site.publish(RIVER_1080, 1)
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-OTHER", 2)
                site.beforeAnswer = { if (it.kind == SiteRequestKind.OPEN) error("The server stops") }
                feeds.run()
                findDownloads().shouldBeEmpty()
                site.beforeAnswer = {}
                restart()
                advance(1.days)
                findDownloads() shouldHaveSize 1
            }
        }

        test("a download that ends right before a stop isn't started again") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-OTHER", 2)
                feeds.run()
                importMovie(findDownloads().single())
                db.execute("DELETE FROM release_feed")
                itemDao.update(version.id, version.metadataId) { it.copy(nextSearchAt = now) }
                restart()
                advance(2.days)
                findDownloads() shouldHaveSize 1
            }
        }

        test("a broken release makes room for the next one") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                site.publish(RIVER_1080, 1)
                site.publish(RIVER_720, 2)
                site.beforeAnswer = {
                    site.problem = ReleaseProviderProblem.NOT_FOUND.takeIf { _ -> it.text == RIVER_1080 }
                }
                feeds.run()
                findDownloads().map { it.releaseTitle } shouldBe listOf(RIVER_720)
            }
        }

        fun WantedVersionRow.key() = WantedKey(id, metadataId)

        suspend fun AutomationFixture.runAll() {
            while (planner.run()) {}
        }

        /** With a release for each of them. */
        suspend fun AutomationFixture.addMovies(
            count: Int,
            site: TimelineSite,
        ): List<WantedVersionRow> =
            List(count) {
                site.publish("Some.Movie.$it.2026.1080p.WEB-DL.x264-GROUP", it + 1)
                addMovie("some$it", "Some Movie $it", availableAt = START_OF_DAY - 200.days)
            }

        test("a release of another year is only downloaded when its site knows the movie") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                db.execute("UPDATE metadata SET imdb_id = 'tt0000042' WHERE id = ?", version.metadataId.value)
                tracking.addTitle(RIVER, "Quiet River", 2026, "tt0000042")
                site.publish("Quiet.River.1080p.WEB-DL.x264-NONE", 1)
                site.publish("Quiet.River.2025.1080p.WEB-DL.x264-EARLIER", 2)
                site.publish("Quiet.River.2027.1080p.WEB-DL.x264-LATER", 3)
                feeds.run()
                itemDao.update(version.id, version.metadataId) { it.copy(nextSearchAt = now) }
                runAll()
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                findStored(version).shouldBeNull()
                site.publish("Quiet.River.2025.1080p.WEB-DL.x264-KNOWN", 4) { imdbId = "tt0000042" }
                readFeed()
                findDownloaded() shouldBe listOf("Quiet.River.2025.1080p.WEB-DL.x264-KNOWN")
            }
        }

        test("a search for many movies takes only as many places as everything else") {
            AutomationFixture(db).setUp(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                val movies = addMovies(8, site)
                planner.searchNow(movies.map { it.key() }, tracking.everybody, ignoresDate = false, isNamed = false)
                runAll()
                findDownloads() shouldHaveSize 5
                site.findRequests(SiteRequestKind.SEARCH).size shouldBe 5
                importMovie(findDownloads().first())
                runAll()
                findDownloads() shouldHaveSize 6
                // One that somebody wants right now doesn't wait.
                val left = movies.first { movie -> findDownloads().none { it.versionId == movie.id } }
                planner.searchNow(listOf(left.key()), tracking.everybody, ignoresDate = false, isNamed = true)
                eventually(10.seconds) { findDownloads() shouldHaveSize 7 }
            }
        }

        test("a search for many movies ends when nobody monitors them, or after two weeks") {
            AutomationFixture(db).setUp(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                val movies = addMovies(3, site)
                planner.searchNow(movies.map { it.key() }, tracking.everybody, ignoresDate = false, isNamed = false)
                tracking.wantedDao.setMonitored(listOf(movies[0].id), false, now)
                item(movies[0]).searchRequestedAt.shouldBeNull()
                item(movies[1]).searchRequestedAt.shouldNotBeNull()

                tracking.libraryDisk.freeBytes = 0
                runAll()
                site.findRequests(SiteRequestKind.SEARCH) shouldHaveSize 2
                movies.drop(1).forEach { findStored(it)?.purpose shouldBe StoredSearchPurpose.WAITING }
                tracking.wantedDao.setMonitored(listOf(movies[1].id), false, now)
                findStored(movies[1]).shouldBeNull()

                val foundAt = now
                clock.advance(25.hours)
                downloads.run()
                item(movies[2]).searchRequestedAt shouldBe foundAt
                clock.advance(14.days)
                tracking.libraryDisk.freeBytes = 1_000_000_000_000
                downloads.check()
                runAll()
                item(movies[2]).searchRequestedAt.shouldBeNull()
                findDownloads().shouldBeEmpty()
            }
        }

        test("a search from before doesn't bring back a deleted movie, or replace a restored file") {
            val changes = listOf<(WantedItemRow) -> WantedItemRow>(
                { it.copy(fileState = WantedFileState.GONE) },
                { it.copy(keepsFile = true) },
            )
            AutomationFixture(db).setUp(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                val movies = addMovies(3, site)
                planner.searchNow(movies.map { it.key() }, tracking.everybody, ignoresDate = false, isNamed = false)
                tracking.libraryDisk.freeBytes = 0
                runAll()
                changes.zip(movies) { change, movie -> itemDao.update(movie.id, movie.metadataId, change) }
                tracking.libraryDisk.freeBytes = 1_000_000_000_000
                clock.advance(20.minutes)
                downloads.run()
                findDownloaded() shouldBe listOf("Some.Movie.2.2026.1080p.WEB-DL.x264-GROUP")
                movies.forEach { findStored(it).shouldBeNull() }
            }
        }

        test("the next release of a failed download needs a free place, and isn't loaded before") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                addMovie("other", "Other Movie")
                site.publish(RIVER_1080, 1)
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-OTHER", 2)
                site.publish("Other.Movie.2026.1080p.WEB-DL.x264-GROUP", 3)
                feeds.run()
                val (river, other) = findDownloads().partition { it.metadataId?.value == RIVER }
                SettingsDao(db).run {
                    createSettings(ServerSettings.all)
                    save(mapOf(ServerSettings.AutomaticDownloadsAtOnce.key to "1"))
                }
                fail(river.single(), AcquisitionReason.WRONG_QUALITY)
                next.run()
                findDownloads() shouldHaveSize 2
                site.findRequests(SiteRequestKind.OPEN) shouldHaveSize 2
                importMovie(other.single())
                next.run()
                findDownloads() shouldHaveSize 3
            }
        }

        test("other movies don't wait for a site that takes long to answer") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val site = addSite()
                val movies = addMovies(2, site)
                // One site is only asked for one thing at a time.
                val title = "Some.Movie.1.2026.1080p.WEB-DL.x264-GROUP"
                site.remove(title)
                addSite("other").publish(title, 2)
                feeds.run()
                val answer = CompletableDeferred<Unit>()
                site.beforeAnswer = { if (it.kind == SiteRequestKind.OPEN && "Movie.0" in it.text) answer.await() }
                coroutineScope {
                    val slow = async(Dispatchers.Default) { downloads.accept(storedId(movies[0]), tracking.everybody) }
                    eventually(5.seconds) { site.findRequests(SiteRequestKind.OPEN) shouldHaveSize 1 }
                    withTimeout(5.seconds) { downloads.accept(storedId(movies[1]), tracking.everybody) }
                    findDownloads().single().versionId shouldBe movies[1].id
                    answer.complete(Unit)
                    slow.await()
                }
                findDownloads() shouldHaveSize 2
            }
        }

        test("an old suggestion stays when a worse release appears") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version, site) = suggest(RIVER_1080)
                val before = findStored(version).shouldNotBeNull()
                clock.advance(2.days)
                site.publish(RIVER_720, 2)
                readFeed()
                findStoredTitles(version) shouldBe listOf(RIVER_1080, RIVER_720)
                findStored(version).shouldNotBeNull().run {
                    id shouldBe before.id
                    foundAt shouldBe before.foundAt
                    searchedAt shouldBe before.searchedAt
                }
            }
        }

        test("a movie whose file isn't known yet isn't downloaded, like after a backup was restored") {
            AutomationFixture(db).setUp().run {
                val names = LibraryImportDao(db).findAll().single()
                LibraryImportDao(db).save(names.copy(titleFolderPattern = "{Movie Title} ({Release Year})"))
                val site = addSite()
                val version = addMovie()
                val folder = tracking.fs.getPath("/movie/Quiet River (2026)").createDirectories()
                val file = folder.resolve("Quiet River (2026).mkv").createFile()
                site.publish(RIVER_1080, 1)
                feeds.run()
                findDownloads().shouldBeEmpty()
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                findStored(version)?.purpose shouldBe StoredSearchPurpose.WAITING
                item(version).lastResult?.topReason shouldBe RefusalReason.UNKNOWN_FILE
                shouldThrow<AcquisitionException> { downloads.accept(storedId(version), tracking.everybody) }.refusal?.reason shouldBe
                    RefusalReason.UNKNOWN_FILE

                // A trailer or a subtitle isn't the movie.
                file.moveTo(folder.resolve("Quiet River (2026)-trailer.mkv"))
                folder.resolve("Quiet River (2026).srt").createFile()
                clock.advance(10.minutes)
                downloads.run()
                findDownloaded() shouldBe listOf(RIVER_1080)
            }
        }

        test("a file that was exchanged isn't replaced before the library knows it") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                addForeignFile(version, RIVER_720, ReleaseOrigin.IMPORTED)
                tracking.fs.getPath("/movie/$RIVER.mkv").writeText("Another file")
                site.publish(RIVER_1080, 1)
                feeds.run()
                findDownloads().shouldBeEmpty()
                item(version).lastResult?.topReason shouldBe RefusalReason.UNKNOWN_FILE
            }
        }

        test("a release doesn't wait anymore when the movie has its file") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val old = List(3) { addMovie("old$it", "Old Movie $it", availableAt = START_OF_DAY - 100.days) }
                repeat(3) { site.publish("Old.Movie.$it.2026.1080p.WEB-DL.x264-GROUP", it + 1) }
                feeds.run()
                val waiting = old.single { findStored(it) != null }
                downloads.check(setOf(waiting.metadataId))
                findStored(waiting).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.WAITING
                addForeignFile(waiting, "Old.Movie.2026.1080p.WEB-DL.x264-GROUP")
                downloads.check(setOf(waiting.metadataId))
                findStored(waiting).shouldBeNull()
            }
        }

        test("a client that doesn't answer is the reason, not the release") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val (version) = suggest(RIVER_1080)
                tracking.torrents.isUnreachable = true
                shouldThrow<DownloadClientException> { downloads.accept(storedId(version), tracking.everybody) }.problem shouldBe
                    DownloadClientProblem.UNREACHABLE
                tracking.torrents.isUnreachable = false
                downloads.accept(storedId(version), tracking.everybody)
                findDownloaded() shouldBe listOf(RIVER_1080)
            }
        }

        suspend fun AutomationFixture.addMovieOfTwoYears(): WantedVersionRow {
            val version = addMovie()
            val dates = listOf("2026-12-20", "2027-03-02").map {
                TitleReleaseDateRow(version.metadataId, ReleaseDateType.CINEMA, it.take(4), LocalDate.parse(it))
            }
            val online = TitleReleaseDateRow(version.metadataId, ReleaseDateType.DIGITAL, "", LocalDate.parse("2026-12-27"))
            db.replaceReleaseDates(version.metadataId, dates + online)
            return version
        }

        test("releases can have every year in which the movie has appeared") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovieOfTwoYears()
                site.publish("Quiet.River.2025.1080p.WEB-DL.x264-EARLIER", 1)
                feeds.run()
                findDownloads().shouldBeEmpty()
                site.publish("Quiet.River.2027.1080p.WEB-DL.x264-LATER", 2)
                readFeed()
                findDownloaded() shouldBe listOf("Quiet.River.2027.1080p.WEB-DL.x264-LATER")
            }
        }

        test("a file is never replaced by a release of another year, which can be of another movie") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovieOfTwoYears()
                site.publish(RIVER_720, 1)
                feeds.run()
                advance(3.days)
                importMovie(findDownloads().single())
                site.publish("Quiet.River.2027.1080p.WEB-DL.x264-LATER", 2)
                readFeed()
                advance(1.days)
                findDownloaded() shouldBe listOf(RIVER_720)
                site.publish(RIVER_1080, 3)
                advance(1.days)
                findDownloaded() shouldBe listOf(RIVER_720, RIVER_1080)
            }
        }

        /** A show with old episodes, all of them missing. */
        suspend fun ShowSimulation.addOldShow(
            episodes: Int = 4,
            includesMissing: Boolean = true,
        ) = addShow("show", "Quiet Show", mapOf(1 to List(episodes) { START_OF_DAY - 100.days }), includesMissing = includesMissing)

        test("a pack that waits keeps its releases for the other episodes when one of them has a file") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val version = addOldShow(includesMissing = false)
                site.publishShow(version, "S01", episodes = 4)
                base.work()
                val stored = base.storedDao.findAll().single()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                stored.itemIds.toSet() shouldHaveSize 4
                addFileOfPerson(stored.itemIds.first())
                base.downloads.check(setOf(version.metadataId))
                base.storedDao
                    .findAll()
                    .single()
                    .itemIds
                    .toSet() shouldBe stored.itemIds.drop(1).toSet()
                findDownloads(version).shouldBeEmpty()
            }
        }

        test("a person accepts or rejects a pack for all of its episodes") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val version = addOldShow(includesMissing = false)
                val first = site.publishShow(version, "S01", episodes = 4)
                val second = site.publishShow(version, "S01", episodes = 4, group = "OTHER")
                base.work()
                val stored = base.storedDao.findAll().single()
                val shown = base.searchDao
                    .findResults(stored.id)
                    .first()
                    .releaseTitle
                base.downloads.reject(stored.id, base.tracking.everybody)
                val left = base.storedDao.findAll().single()
                left.itemIds.toSet() shouldBe stored.itemIds.toSet()
                base.searchDao.findResults(left.id).map { it.releaseTitle } shouldBe listOf(first, second) - shown
                base.downloads.accept(left.id, base.tracking.everybody)
                val download = findDownloads(version).single()
                (download.releaseTitle != shown) shouldBe true
                findEpisodes(download) shouldHaveSize 4
                base.storedDao.findAll().shouldBeEmpty()
            }
        }

        test("accepted releases also replace the files of episodes with other numbers by now") {
            ShowSimulation(db).setUp(AutomationMode.SUGGEST).run {
                val site = addSite()
                val version = addShow("show", "Quiet Show", mapOf(1 to List(2) { START_OF_DAY - 100.days }), includesMissing = true)
                base.showCheck.check(version.metadataId) shouldBe true
                base.onStep()
                for (episode in 1..2) {
                    base.itemDao.update(version.id, MetadataId("show-s1e$episode")) { it.copy(suggestsBecause = SuggestReason.RENUMBERED) }
                }
                site.publishShow(version, "S01E01")
                base.feeds.run()
                val id = base.storedDao
                    .findAll()
                    .single()
                    .id
                base.downloads.accept(id, base.tracking.everybody)
                items(version).getValue("s1e1").suggestsBecause.shouldBeNull()
                items(version).getValue("s1e2").suggestsBecause shouldBe SuggestReason.RENUMBERED
            }
        }

        test("only two old episodes of a show load at once, and new ones besides") {
            ShowSimulation(db).setUp().run {
                loadTime = 5.hours
                val startedAt = now
                val site = addSite(hasLatest = false)
                val version = addShow(
                    "show",
                    "Quiet Show",
                    mapOf(1 to List(4) { START_OF_DAY - 100.days }, 2 to listOf(START_OF_DAY - 1.days, START_OF_DAY + 30.days)),
                    includesMissing = true,
                )
                repeat(4) { site.publishShow(version, "S01E0${it + 1}") }
                site.publishShow(version, "S02E01")
                base.advance(8.hours)
                val downloads = findDownloads(version)
                downloads.filter { "S01" in it.releaseTitle && it.createdAt < startedAt + 3.hours } shouldHaveSize 2
                downloads.count { "S02" in it.releaseTitle } shouldBe 1
            }
        }
    })
