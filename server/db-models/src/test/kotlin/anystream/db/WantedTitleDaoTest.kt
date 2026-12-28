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
package anystream.db

import anystream.models.ColonStyle
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.EpisodeStyle
import anystream.models.FileTransfer
import anystream.models.LibraryImportCheckRow
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.QualityProfileId
import anystream.models.SuggestReason
import anystream.models.TitleAvailability
import anystream.models.WantedVersionRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class WantedTitleDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        test("a title is added once for each library") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val other = library.addDirectory(MediaKind.MOVIE).libraryId
            val first = createWantedVersion(movie, movies)
            dao.add(createWantedTitle(movie), first) shouldBe first
            dao.add(createWantedTitle(movie), createWantedVersion(movie, movies, 2)) shouldBe first
            dao.add(createWantedTitle(movie), createWantedVersion(movie, other, 3))
            dao.find(movie)?.versions?.map { it.libraryId } shouldBe listOf(movies, other)
            dao.find(movie, ContentAccess(setOf(other)))?.versions?.map { it.libraryId } shouldBe listOf(other)
            dao.find(movie, ContentAccess(emptySet())).shouldBeNull()

            dao.delete(movie, setOf(other)).shouldBeTrue()
            dao.find(movie).shouldNotBeNull().versions shouldBe listOf(first)
            dao.delete(movie).shouldBeTrue()
            dao.find(movie).shouldBeNull()
            dao.delete(movie).shouldBeFalse()
        }

        test("changed versions keep their folder in the same library") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val other = library.addDirectory(MediaKind.MOVIE).libraryId
            val first = createWantedVersion(movie, movies)
            dao.add(createWantedTitle(movie), first)
            dao.setFolder(first.id, "Movie (2024)")
            dao.setFolder(first.id, "Other")

            val second = createWantedVersion(movie, other, 2)
            dao.saveVersions(movie, listOf(first.copy(label = "1080p"), second))
            dao.find(movie)?.versions shouldBe listOf(first.copy(label = "1080p", folder = "Movie (2024)"), second)
            dao.saveVersions(movie, listOf(first.copy(libraryId = other)))
            dao.find(movie)?.versions shouldBe listOf(first.copy(libraryId = other))
        }

        test("a title can get several versions in one library") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val versions = listOf(createWantedVersion(movie, movies), createWantedVersion(movie, movies, 2))
            versions.forEach { dao.addVersion(createWantedTitle(movie), it) shouldBe it }
            dao.find(movie)?.versions shouldBe versions
        }

        test("all wanted movies are found, without shows and what a user can't see") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movies = library.libraryId(MediaKind.MOVIE)
            val hidden = library.addDirectory(MediaKind.MOVIE).libraryId
            val movie = library.addMovie("movie", hasFile = false)
            val other = library.addMovie("other", hasFile = false)
            val show = library.addShow("show", mapOf(1 to 1))
            val versions =
                listOf(createWantedVersion(movie, movies), createWantedVersion(movie, hidden, 2), createWantedVersion(other, hidden))
            versions.forEach { dao.addVersion(createWantedTitle(it.metadataId), it) }
            dao.addVersion(createWantedTitle(show), createWantedVersion(show, library.libraryId(MediaKind.TV)))

            dao.findMovies().associate { it.title.metadataId to it.versions } shouldBe versions.groupBy { it.metadataId }
            dao.findMovies(ContentAccess(libraryIds = setOf(movies))).single().versions shouldBe versions.take(1)
        }

        test("each version is monitored on its own, and only turning it on changes the time") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val first = createWantedVersion(movie, movies)
            val second = createWantedVersion(movie, movies, 2).copy(isMonitored = false, monitoredAt = null)
            listOf(first, second).forEach { dao.addVersion(createWantedTitle(movie), it) }

            val later = ACQUISITION_TIME + 1.hours
            dao.setMonitored(listOf(first.id, second.id), true, later)
            dao.find(movie)?.versions shouldBe listOf(first, second.copy(isMonitored = true, monitoredAt = later))
            dao.setMonitored(listOf(second.id), false, later + 1.hours)
            dao.find(movie)?.versions shouldBe listOf(first, second.copy(isMonitored = false, monitoredAt = later))
        }

        test("turning a version off and on doesn't repeat its searches, but forgets what went wrong") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val version = createWantedVersion(movie, library.addDirectory(MediaKind.MOVIE).libraryId)
            dao.add(createWantedTitle(movie), version)
            val item = createWantedItem(version).copy(lastSearchAt = ACQUISITION_TIME, suggestsBecause = SuggestReason.CANCELLED)
            items.save(listOf(item))

            suspend fun turnOffAndOn(now: Instant): WantedVersionRow? {
                dao.setMonitored(listOf(version.id), false, now)
                dao.setMonitored(listOf(version.id), true, now)
                return dao.findVersion(version.id)
            }
            val soon = ACQUISITION_TIME + 10.days
            turnOffAndOn(soon) shouldBe version
            items.find(version.id, movie) shouldBe item.copy(suggestsBecause = null, attemptsResetAt = soon)
            val existing = item.copy(suggestsBecause = SuggestReason.EXISTING)
            items.save(listOf(existing))
            val later = ACQUISITION_TIME + 31.days
            // The same with all settings of a title.
            dao.saveVersions(movie, listOf(version.copy(isMonitored = false)), later)
            dao.saveVersions(movie, listOf(version.copy(isMonitored = true)), later)
            dao.findVersion(version.id) shouldBe version.copy(monitoredAt = later)
            items.find(version.id, movie) shouldBe existing
        }

        test("many are changed at once, and what isn't named stays") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val libraryId = library.addDirectory(MediaKind.MOVIE).libraryId
            val versions = listOf("first", "second").map { createWantedVersion(library.addMovie(it, hasFile = false), libraryId) }
            versions.forEach { dao.add(createWantedTitle(it.metadataId), it) }
            val ids = versions.map { it.id }
            dao.changeAll(ids, versions.take(1).map { it.metadataId }, null, null, TitleAvailability.CINEMA, ACQUISITION_TIME)
            dao.findMovies().associate { it.title.metadataId.value to it.title.availability } shouldBe
                mapOf("first" to TitleAvailability.CINEMA, "second" to null)
            ids.map { dao.findVersion(it) } shouldBe versions
            val other = QualityProfileId("000000000000000000000002")
            dao.changeAll(ids, emptyList(), false, other, null, ACQUISITION_TIME)
            ids.map { dao.findVersion(it) } shouldBe versions.map { it.copy(isMonitored = false, qualityProfileId = other) }
        }

        test("changed versions keep the program that takes care of them") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val source = createImportSource()
            ImportSourceDao(db).save(source)
            val managed = createWantedVersion(movie, movies).copy(managedBy = source.id)
            val own = createWantedVersion(movie, movies, 2)
            listOf(managed, own).forEach { dao.addVersion(createWantedTitle(movie), it) }

            dao.saveVersions(movie, listOf(managed.copy(managedBy = null, label = "4K"), own.copy(managedBy = source.id)))
            dao.find(movie)?.versions shouldBe listOf(managed.copy(label = "4K"), own)
        }

        test("a limited user sees a wanted title without files") {
            val library = TestLibrary(db)
            val movie = library.addMovie("movie", hasFile = false)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val access = ContentAccess(setOf(movies))
            val metadata = MetadataDao(db)
            metadata.find(movie, access).shouldBeNull()
            WantedTitleDao(db).add(createWantedTitle(movie), createWantedVersion(movie, movies))
            metadata.find(movie, access)?.id shouldBe movie
            metadata.find(movie, access.copy(maxAge = 12)).shouldBeNull()
            metadata.find(movie, ContentAccess(emptySet())).shouldBeNull()
        }

        test("lists of all libraries leave out what has no file yet") {
            val library = TestLibrary(db)
            val metadata = MetadataDao(db)
            val dao = WantedTitleDao(db)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val wanted = library.addMovie("wanted", hasFile = false)
            val complete = library.addMovie("complete")
            listOf(wanted, complete).forEach { dao.add(createWantedTitle(it), createWantedVersion(it, movies)) }

            suspend fun find(access: ContentAccess) =
                metadata.findLibraryTitles(MediaType.MOVIE, libraryId = null, access = access).map { it.id }
            find(ContentAccess.All) shouldBe listOf(complete)
            find(ContentAccess(setOf(movies))) shouldBe listOf(complete)

            library.addFile(wanted)
            find(ContentAccess.All).toSet() shouldBe setOf(complete, wanted)
        }

        test("the names of a library are replaced and removed") {
            val library = TestLibrary(db)
            val dao = LibraryImportDao(db)
            val directory = library.addDirectory(MediaKind.MOVIE)
            val import = LibraryImportRow(
                libraryId = directory.libraryId,
                directoryId = directory.id,
                titleFolderPattern = "{Movie Title}",
                filePattern = "{Movie Title}",
                colonStyle = ColonStyle.SMART,
                episodeStyle = EpisodeStyle.PREFIXED_RANGE,
            )
            dao.save(import)
            dao.save(import.copy(directoryId = null, filePattern = "{Movie Title} ({Release Year})"))
            dao.find(directory.libraryId) shouldBe import.copy(directoryId = null, filePattern = "{Movie Title} ({Release Year})")

            val client = DownloadClientId("client")
            db.execute(
                "INSERT INTO download_client VALUES " +
                    "('client', 'SABNZBD', 'USENET', '', TRUE, '', NULL, NULL, '', NULL, '[]', NULL, NULL, TRUE, TRUE, 0, 0, 0, TRUE, '')",
            )
            val check = LibraryImportCheckRow(client, directory.id, FileTransfer.LINK, null, ACQUISITION_TIME)
            dao.saveChecks(client, listOf(check))
            dao.saveChecks(client, listOf(check.copy(transfer = FileTransfer.COPY)))
            dao.findChecks() shouldBe listOf(check.copy(transfer = FileTransfer.COPY))

            dao.delete(directory.libraryId).shouldBeTrue()
            dao.findAll().shouldBeEmpty()
            dao.delete(directory.libraryId).shouldBeFalse()
        }

        test("the order of the episodes can be confirmed") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val show = library.addShow("show", mapOf(1 to 1))
            dao.setConfirmedOrder(show, "aired") shouldBe false
            dao.add(createWantedTitle(show), createWantedVersion(show, library.libraryId(MediaKind.TV)))
            dao.setConfirmedOrder(show, "aired") shouldBe true
            dao.find(show)?.title shouldBe createWantedTitle(show).copy(confirmedOrder = "aired")
        }
    })
