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

import anystream.acquisition.importing.ImportFixture
import anystream.acquisition.importing.MOVIE_PATH
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.importing.createStream
import anystream.acquisition.tracking.Requester
import anystream.db.DeletedTitleDao
import anystream.db.ImportSourceDao
import anystream.db.MediaLinkDao
import anystream.db.MediaRequestDao
import anystream.db.QualityProfileDao
import anystream.db.SeasonGroupDao
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.db.createWantedTitle
import anystream.db.replaceReleaseDates
import anystream.db.replaceTitleSearch
import anystream.db.tables.references.METADATA
import anystream.library.observability.NotificationBus
import anystream.models.AvailabilityBasis
import anystream.models.ContentAccess
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.ReleaseOrigin
import anystream.models.TitleReleaseDateRow
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.Notification
import anystream.models.api.WantedKey
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val WEB_720 = "Quiet.River.2024.720p.WEB-DL.x264-GROUP"
private const val WEB_1080 = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"

class WantedItemsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val movie = MetadataId("movie")

        class Fixture(
            val files: ImportFixture,
        ) {
            val dao = WantedItemDao(db)
            val clock = files.clock
            val now get() = clock.now()
            val bus = NotificationBus()
            val dates = TitleReleaseDateDao(db)
            val wantedItems = WantedItems(
                wantedDao = files.wanted,
                itemDao = dao,
                dateDao = dates,
                searchDao = TitleSearchDao(db),
                metadataDao = files.metadata,
                profileDao = QualityProfileDao(db),
                releaseDao = files.releases,
                mediaLinkDao = files.links,
                libraryDao = files.libraries,
                requestDao = MediaRequestDao(db),
                deletedTitles = DeletedTitles(DeletedTitleDao(db), files.libraries, files.library, fs),
                seasonGroups = SeasonGroups(SeasonGroupDao(db), files.wanted),
                library = files.library,
                states = files.states,
                bus = bus,
                titleLocks = TitleLocks(),
                fs = fs,
                clock = clock,
            )

            suspend fun refresh() = wantedItems.refresh(listOf(movie))

            suspend fun item(version: WantedVersionRow): WantedItemRow = dao.find(version.id, movie).shouldNotBeNull()

            suspend fun refreshed(version: WantedVersionRow): WantedItemRow {
                refresh()
                return item(version)
            }

            suspend fun setDates(vararg values: Pair<ReleaseDateType, String>) {
                db.replaceReleaseDates(movie, values.map { (type, date) -> TitleReleaseDateRow(movie, type, "", LocalDate.parse(date)) })
                db.replaceTitleSearch(TitleSearchInfoRow(movie, datesLoadedAt = now), emptyList())
            }

            suspend fun addFile(
                version: WantedVersionRow?,
                name: String = WEB_720,
                path: String = MOVIE_PATH,
            ): MediaLink = files.addPresent(path, listOf(movie), release = files.releaseOf(version?.id, name))

            /** Like the scanner, for a file that was deleted outside of the server. */
            fun markMissing(link: MediaLink) {
                db.execute("UPDATE media_link SET missing_since = ? WHERE id = ?", "$now", link.id.value)
            }
        }

        suspend fun fixture() = Fixture(ImportFixture(db, fs).prepare())

        test("a missing movie gets its date and the first search") {
            fixture().run {
                val version = files.addVersion("movie")
                setDates(ReleaseDateType.DIGITAL to "2024-08-01")
                refreshed(version) shouldBe WantedItemRow(
                    versionId = version.id,
                    metadataId = movie,
                    availableAt = Instant.parse("2024-08-01T00:00:00Z"),
                    availabilityBasis = AvailabilityBasis.HOME_RELEASE,
                    fileState = WantedFileState.NONE,
                    keepsFile = false,
                    isMonitored = true,
                    nextSearchAt = version.monitoredAt,
                )
                dao.update(version.id, movie) { it.copy(lastSearchAt = now) }
                refreshed(version).nextSearchAt shouldBe version.monitoredAt?.plus(7.days)
            }
        }

        test("until its dates were loaded, only the known one counts") {
            fixture().run {
                val version = files.addVersion("movie")
                db.replaceReleaseDates(
                    movie,
                    listOf(TitleReleaseDateRow(movie, ReleaseDateType.DIGITAL, "", LocalDate.parse("2024-08-01"))),
                )
                refreshed(version).run {
                    availabilityBasis shouldBe AvailabilityBasis.ESTIMATED
                    availableAt shouldBe Instant.parse("2025-05-01T00:00:00Z")
                }
            }
        }

        test("a date that moves or disappears moves the search") {
            fixture().run {
                val version = files.addVersion("movie")
                setDates(ReleaseDateType.DIGITAL to "2027-02-01")
                refreshed(version).nextSearchAt shouldBe Instant.parse("2027-02-01T00:00:00Z")
                setDates(ReleaseDateType.DIGITAL to "2027-01-10")
                refreshed(version).nextSearchAt shouldBe Instant.parse("2027-01-10T00:00:00Z")
                setDates()
                db.update(METADATA).setNull(METADATA.FIRST_AVAILABLE_AT).execute()
                refreshed(version).run {
                    availabilityBasis shouldBe AvailabilityBasis.NO_DATE
                    nextSearchAt.shouldBeNull()
                }
            }
        }

        test("a time that somebody else has chosen stays, unless the clock was wrong") {
            fixture().run {
                val version = files.addVersion("movie")
                setDates(ReleaseDateType.DIGITAL to "2024-08-01")
                refresh()
                dao.update(version.id, movie) { it.copy(lastSearchAt = now, nextSearchAt = now + 1.hours) }
                refreshed(version).nextSearchAt shouldBe now + 1.hours
                dao.update(version.id, movie) { it.copy(lastSearchAt = now + 700.days, nextSearchAt = now + 730.days) }
                refreshed(version).nextSearchAt shouldBe version.monitoredAt?.plus(7.days)
            }
        }

        test("nothing is planned for movies that aren't monitored, or that another program takes care of") {
            fixture().run {
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                val unmonitored = files.addVersion("movie") { it.copy(isMonitored = false, monitoredAt = null) }
                val managed = files.addVersion("movie", 2) { it.copy(managedBy = source.id) }
                setDates(ReleaseDateType.DIGITAL to "2024-08-01")
                refreshed(unmonitored).run {
                    fileState shouldBe WantedFileState.NONE
                    nextSearchAt.shouldBeNull()
                }
                item(managed).nextSearchAt.shouldBeNull()
            }
        }

        test("a file is judged by what is known about it") {
            fixture().run {
                val version = files.addVersion("movie")
                val link = addFile(version)
                refreshed(version).fileState shouldBe WantedFileState.BELOW_TARGET
                files.releases.save(files.releaseOf(version.id, WEB_1080).copy(mediaLinkId = link.id))
                refreshed(version).run {
                    fileState shouldBe WantedFileState.COMPLETE
                    nextSearchAt.shouldBeNull()
                }
                // Without a source, nobody knows whether another one is better.
                files.releases.save(files.releaseOf(version.id, "Quiet River (2024) 720p").copy(mediaLinkId = link.id))
                refreshed(version).fileState shouldBe WantedFileState.UNKNOWN_SOURCE
            }
        }

        test("only for an imported file, a better one is searched") {
            fixture().run {
                val version = files.addVersion("movie")
                setDates(ReleaseDateType.DIGITAL to "2024-08-01")
                val link = addFile(version)
                refreshed(version).nextSearchAt.shouldBeNull()
                val release = files.releaseOf(version.id, WEB_720).copy(mediaLinkId = link.id, importedAt = now)
                files.releases.save(release)
                refreshed(version).nextSearchAt shouldBe now + 30.days
                files.releases.save(release.copy(origin = ReleaseOrigin.FILE_NAME))
                refreshed(version).nextSearchAt.shouldBeNull()
            }
        }

        test("the only file of a movie becomes that of its version") {
            fixture().run {
                val version = files.addVersion("movie")
                val link = files.addPresent("/movies/Quiet River (2024)/$WEB_720.mkv", listOf(movie))
                refreshed(version).fileState shouldBe WantedFileState.BELOW_TARGET
                files.releases.find(link.id).shouldNotBeNull().run {
                    versionId shouldBe version.id
                    origin shouldBe ReleaseOrigin.FILE_NAME
                }
            }
        }

        test("what an import has stored about a file stays") {
            fixture().run {
                val version = files.addVersion("movie")
                val link = addFile(version = null)
                refresh()
                files.releases.find(link.id).shouldNotBeNull().run {
                    versionId shouldBe version.id
                    origin shouldBe ReleaseOrigin.IMPORTED
                    releaseTitle shouldBe WEB_720
                }
                // An import was faster and has bound it to another version.
                val other = files.addVersion("movie", 2)
                files.releases.save(files.releaseOf(other.id, WEB_1080).copy(mediaLinkId = link.id))
                dao.bindFile(files.releaseOf(version.id, WEB_720).copy(mediaLinkId = link.id))
                files.releases.find(link.id)?.versionId shouldBe other.id
            }
        }

        test("nobody knows which file is that of which version") {
            fixture().run {
                val version = files.addVersion("movie")
                val first = addFile(version = null)
                val second = addFile(version = null, path = "/movies/Quiet River (2024)/other.mkv")
                refreshed(version).run {
                    fileState shouldBe WantedFileState.UNCLEAR
                    nextSearchAt.shouldBeNull()
                }
                files.releases
                    .find(first.id)
                    ?.versionId
                    .shouldBeNull()

                val file = files.releases.findVideos(version.libraryId, listOf(movie)).first { it.link.id == second.id }
                wantedItems.chooseFile(version, movie, file).shouldBeEmpty()
                item(version).run {
                    fileState shouldBe WantedFileState.BELOW_TARGET
                    keepsFile shouldBe true
                    nextSearchAt.shouldBeNull()
                }
                files.releases.find(second.id)?.versionId shouldBe version.id
                files.releases
                    .find(first.id)
                    ?.versionId
                    .shouldBeNull()
            }
        }

        test("a file of one version isn't that of another one") {
            fixture().run {
                val first = files.addVersion("movie")
                val second = files.addVersion("movie", 2)
                val link = addFile(first)
                refreshed(first).fileState shouldBe WantedFileState.BELOW_TARGET
                item(second).fileState shouldBe WantedFileState.NONE
                files.releases.save(files.releaseOf(null, WEB_720).copy(mediaLinkId = link.id))
                refreshed(first).fileState shouldBe WantedFileState.UNCLEAR
                item(second).fileState shouldBe WantedFileState.UNCLEAR
            }
        }

        test("a deleted file doesn't come back by itself") {
            fixture().run {
                val version = files.addVersion("movie")
                setDates(ReleaseDateType.DIGITAL to "2024-08-01")
                val link = addFile(version)
                refresh()
                markMissing(link)
                refreshed(version).run {
                    fileState shouldBe WantedFileState.GONE
                    nextSearchAt.shouldBeNull()
                }
                // In the server, nothing is left of it.
                MediaLinkDao(db).deleteById(link.id)
                refreshed(version).fileState shouldBe WantedFileState.GONE
                addFile(version, WEB_1080)
                refreshed(version).fileState shouldBe WantedFileState.COMPLETE
            }
        }

        test("a disk that is away isn't a deleted file") {
            fixture().run {
                val version = files.addVersion("movie")
                val link = addFile(version)
                val before = refreshed(version)
                markMissing(link)
                files.library.isConnected = false
                refreshed(version) shouldBe before
                files.library.isConnected = true
                refreshed(version).fileState shouldBe WantedFileState.GONE
            }
        }

        test("a person can have a deleted movie searched again") {
            fixture().run {
                val version = files.addVersion("movie")
                setDates(ReleaseDateType.DIGITAL to "2024-08-01")
                val link = addFile(version)
                refresh()
                markMissing(link)
                refresh()
                dao.update(version.id, movie) { it.copy(keepsFile = true) }
                item(version).fileState shouldBe WantedFileState.GONE
                wantedItems.allowAgain(listOf(WantedKey(version.id, movie)))
                item(version).run {
                    fileState shouldBe WantedFileState.NONE
                    keepsFile shouldBe false
                    releasesResetAt shouldBe now
                }
            }
        }

        test("a restored file is kept, and only by the version that it belonged to") {
            fixture().run {
                val version = files.addVersion("movie")
                val other = files.addVersion("movie", 2)
                addFile(version)
                files.run(files.addMovieDownload { it.copy(versionId = version.id) })
                refreshed(version).fileState shouldBe WantedFileState.COMPLETE
                val old = files.recycledFiles().single()
                files.history.restore(old.id, Requester(null, ContentAccess.All))
                item(version).keepsFile shouldBe true
                item(other).keepsFile shouldBe false
                refreshed(version).nextSearchAt.shouldBeNull()
            }
        }

        test("a preview doesn't store anything") {
            fixture().run {
                addFile(version = null)
                val version = anystream.db.createWantedVersion(movie, checkNotNull(files.movies.libraryId))
                val found = wantedItems.preview(listOf(WantedTitle(createWantedTitle(movie), listOf(version))))
                found[WantedKey(version.id, movie)]?.fileState shouldBe WantedFileState.BELOW_TARGET
                files.wanted.find(movie).shouldBeNull()
                dao.findAll().shouldBeEmpty()
                files.releases
                    .findVideos(version.libraryId, listOf(movie))
                    .single()
                    .release
                    ?.versionId
                    .shouldBeNull()
            }
        }

        test("nothing is monitored of a show without a rule") {
            fixture().run {
                files.addVersion("show")
                wantedItems.repair()
                val episodes = dao.findAll()
                episodes.map { it.metadataId.value }.toSet() shouldBe setOf("e1", "e2", "e3")
                episodes.mapNotNull { it.nextSearchAt }.shouldBeEmpty()
                episodes.none { it.isMonitored == true } shouldBe true
            }
        }

        test("a movie that somebody waits for is refreshed earlier") {
            fixture().run {
                val version = files.addVersion("movie") { it.copy(isMonitored = false, monitoredAt = null) }
                setDates(ReleaseDateType.CINEMA to "2026-12-25")

                suspend fun findRefresh() = files.metadata.find(movie)?.nextRefreshAt
                val later = (now + 30.days).toEpochMilliseconds()
                db.update(METADATA).set(METADATA.NEXT_REFRESH_AT, later).execute()
                refresh()
                findRefresh() shouldBe later
                files.wanted.setMonitored(listOf(version.id), true, now)
                refresh()
                findRefresh() shouldBe (now + 12.hours).toEpochMilliseconds()
                files.clock.advance(2.hours)
                refresh()
                findRefresh() shouldBe (now - 2.hours + 12.hours).toEpochMilliseconds()
            }
        }

        test("changes of files, downloads and metadata are followed") {
            fixture().run {
                val version = files.addVersion("movie")
                val scope = CoroutineScope(Dispatchers.Default)
                try {
                    wantedItems.start(scope)
                    eventually(10.seconds) { item(version).fileState shouldBe WantedFileState.NONE }
                    val changed = scope.async(start = CoroutineStart.UNDISPATCHED) { wantedItems.changes.first() }
                    addFile(version)
                    bus.emit(Notification.MediaChanged(version.libraryId))
                    eventually(10.seconds) { item(version).fileState shouldBe WantedFileState.BELOW_TARGET }
                    changed.await() shouldBe setOf(movie)
                    setDates(ReleaseDateType.DIGITAL to "2024-09-01")
                    bus.emit(Notification.MediaProcessingEnded(movie))
                    eventually(10.seconds) { item(version).availabilityBasis shouldBe AvailabilityBasis.HOME_RELEASE }
                } finally {
                    scope.cancel()
                }
            }
        }

        test("a movie whose disk was away when it was added isn't missing") {
            fixture().run {
                val link = files.addPresent(MOVIE_PATH, listOf(movie))
                markMissing(link)
                files.library.isConnected = false
                val version = files.addVersion("movie")
                setDates(ReleaseDateType.DIGITAL to "2024-08-01")
                refreshed(version).run {
                    fileState shouldBe WantedFileState.UNCLEAR
                    nextSearchAt.shouldBeNull()
                }
                files.library.isConnected = true
                refreshed(version).fileState shouldBe WantedFileState.GONE
            }
        }

        test("a file that was deleted before the movie was added is only missing") {
            fixture().run {
                markMissing(files.addPresent(MOVIE_PATH, listOf(movie)))
                refreshed(files.addVersion("movie")).fileState shouldBe WantedFileState.NONE
            }
        }

        test("nobody knows which file is the better one when a second one appears") {
            fixture().run {
                val version = files.addVersion("movie")
                val link = addFile(version)
                files.releases.save(files.releaseOf(version.id, WEB_720).copy(mediaLinkId = link.id, importedAt = now))
                refreshed(version).fileState shouldBe WantedFileState.BELOW_TARGET
                addFile(version = null, path = "/movies/Quiet River (2024)/other.mkv")
                refreshed(version).run {
                    fileState shouldBe WantedFileState.UNCLEAR
                    nextSearchAt.shouldBeNull()
                }
            }
        }

        test("without a resolution, nobody knows whether another file is better") {
            fixture().run {
                val version = files.addVersion("movie")
                val link = addFile(version, "Quiet.River.2024.WEB-DL.x264-GROUP")
                refreshed(version).fileState shouldBe WantedFileState.UNKNOWN_SOURCE
                MediaLinkDao(db).insertStreamDetails(listOf(createStream(link, height = 720)))
                refreshed(version).fileState shouldBe WantedFileState.BELOW_TARGET
            }
        }

        test("an open search of a person ends when the file is deleted") {
            fixture().run {
                val version = files.addVersion("movie")
                val link = addFile(version)
                refresh()
                dao.update(version.id, movie) { it.copy(searchRequestedAt = now) }
                refreshed(version).searchRequestedAt shouldBe now
                markMissing(link)
                refreshed(version).searchRequestedAt.shouldBeNull()
            }
        }
    })
