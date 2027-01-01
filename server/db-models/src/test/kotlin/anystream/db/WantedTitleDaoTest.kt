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

import anystream.db.tables.references.METADATA
import anystream.models.ChosenBy
import anystream.models.ColonStyle
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.EpisodeStyle
import anystream.models.FileTransfer
import anystream.models.LibraryImportCheckRow
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import anystream.models.OrderPlace
import anystream.models.QualityProfileId
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseOrderRow
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.TitleAvailability
import anystream.models.UserId
import anystream.models.WantedVersionRow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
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

        test("the second version stays when only the first one is removed") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val movies = library.addDirectory(MediaKind.MOVIE).libraryId
            val first = createWantedVersion(movie, movies)
            val second = createWantedVersion(movie, movies, 2).copy(followsId = first.id)
            listOf(first, second).forEach { dao.addVersion(createWantedTitle(movie), it) }
            dao.findSecondVersions(listOf(first.id, second.id)) shouldBe listOf(second)

            dao.saveVersions(movie, listOf(first, second.copy(followsId = null)))
            dao.find(movie)?.versions shouldBe listOf(first, second)
            dao.saveVersions(movie, listOf(second))
            dao.find(movie)?.versions shouldBe listOf(second.copy(followsId = null))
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

        class ShowFixture {
            val dao = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val choices = MonitoringChoiceDao(db)
            val stored = StoredReleaseDao(db)
            val library = TestLibrary(db)
            val now = ACQUISITION_TIME
            lateinit var version: WantedVersionRow

            /** With the version turned off. */
            suspend fun setUp(): ShowFixture {
                val show = library.addShow("show", mapOf(1 to 2, 2 to 2), hasFile = { _, _ -> false }, airedAt = now)
                version = createWantedVersion(show, library.libraryId(MediaKind.TV)).copy(isMonitored = false, monitoredAt = null)
                dao.add(createWantedTitle(show), version)
                items.save(listOf("s1e1", "s1e2", "s2e1", "s2e2").map { item(it).copy(isMonitored = false) })
                return this
            }

            fun item(name: String) = createEpisodeItem(version, MetadataId("show-$name"))

            fun season(
                number: Int,
                order: String = "",
            ) = MonitoredSeasonRow(version.metadataId, number, order, isMonitored = false, chosenAt = now)

            fun episode(name: String) =
                MonitoredEpisodeRow(MetadataId("show-$name"), version.metadataId, isMonitored = true, chosenAt = now)
        }

        test("a show is turned on together with its rule, choices and episodes") {
            ShowFixture().setUp().run {
                val until = now + 1.days
                val change = MonitoringChange(seasons = listOf(season(1)), episodes = listOf(episode("s1e2")))
                dao.turnOn(
                    metadataId = version.metadataId,
                    versionIds = listOf(version.id),
                    now = now,
                    takesOldUntil = until,
                    choices = change,
                    changeTitle = { it.copy(rule = MonitoringRule.ALL, ruleSetAt = now) },
                ) { present, item ->
                    present.isMonitored shouldBe true
                    item.copy(isMonitored = item.metadataId.value != "show-s1e1")
                } shouldBe true
                val title = dao.find(version.metadataId).shouldNotBeNull()
                title.title.rule shouldBe MonitoringRule.ALL
                title.title.ruleSetAt shouldBe now
                title.versions.single() shouldBe version.copy(isMonitored = true, monitoredAt = now, takesOldUntil = until)
                choices.find(version.metadataId).run {
                    seasons shouldBe change.seasons
                    episodes shouldBe change.episodes
                }
                items.findAll().count { it.isMonitored == true } shouldBe 3

                // Only what airs from now on.
                dao.turnOn(version.metadataId, listOf(version.id), now + 1.hours) { _, item -> item }
                dao.findVersion(version.id) shouldBe version.copy(isMonitored = true, monitoredAt = now)
            }
        }

        test("other settings of a version don't change until when old episodes are wanted") {
            ShowFixture().setUp().run {
                val until = now + 1.days
                dao.turnOn(version.metadataId, listOf(version.id), now, takesOldUntil = until) { _, item -> item }
                val changed = version.copy(isMonitored = true, monitoredAt = null, label = "4K")
                dao.saveVersions(version.metadataId, listOf(changed), now + 1.hours)
                dao.findVersion(version.id) shouldBe changed.copy(monitoredAt = now, takesOldUntil = until)
            }
        }

        test("what has aired while a show was off doesn't look new, even when an episode was searched a short time ago") {
            ShowFixture().setUp().run {
                dao.turnOn(version.metadataId, listOf(version.id), now) { _, item -> item }
                items.save(listOf(item("s1e1").copy(lastSearchAt = now + 5.days)))
                dao.setMonitored(listOf(version.id), false, now + 6.days)
                val later = now + 24.days
                dao.turnOn(version.metadataId, listOf(version.id), later) { _, item -> item }
                dao.findVersion(version.id)?.monitoredAt shouldBe later
                items.find(version.id, MetadataId("show-s1e1"))?.lastSearchAt shouldBe now + 5.days
            }
        }

        test("nothing is turned on when anything goes wrong") {
            ShowFixture().setUp().run {
                val before = dao.find(version.metadataId)
                shouldThrow<IllegalStateException> {
                    dao.turnOn(
                        metadataId = version.metadataId,
                        versionIds = listOf(version.id),
                        now = now,
                        choices = MonitoringChange(seasons = listOf(season(1))),
                        changeTitle = { it.copy(rule = MonitoringRule.ALL) },
                    ) { _, item -> if (item.metadataId.value == "show-s2e2") error("Stop") else item.copy(isMonitored = true) }
                }
                dao.find(version.metadataId) shouldBe before
                choices.find(version.metadataId).seasons.shouldBeEmpty()
                items.findAll().none { it.isMonitored == true } shouldBe true
                dao.turnOn(MetadataId("other"), listOf(version.id), now) { _, item -> item } shouldBe false
            }
        }

        test("choices are replaced and removed, and those of another order end with a new one") {
            ShowFixture().setUp().run {
                val show = version.metadataId
                choices.findAll(listOf(show)).keys.shouldBeEmpty()
                choices.change(show, MonitoringChange(seasons = listOf(season(1), season(2)), episodes = listOf(episode("s1e1"))))
                choices.change(show, MonitoringChange(seasons = listOf(season(1).copy(isMonitored = true)), removedSeasons = setOf(2)))
                choices.find(show).seasons shouldBe listOf(season(1).copy(isMonitored = true))
                choices.change(show, MonitoringChange(seasons = listOf(season(2, order = "dvd"))))
                choices.find(show).run {
                    seasons shouldBe listOf(season(2, order = "dvd"))
                    episodes shouldBe listOf(episode("s1e1"))
                }
                choices.change(show, MonitoringChange(removedEpisodes = setOf(MetadataId("show-s1e1"))))
                choices.find(show).episodes.shouldBeEmpty()
                choices.change(show, MonitoringChange(episodes = listOf(episode("s2e1")), removesAll = true))
                choices.find(show).run {
                    seasons.shouldBeEmpty()
                    episodes shouldBe listOf(episode("s2e1"))
                }
                dao.delete(show) shouldBe true
                choices.findAll(listOf(show)).keys.shouldBeEmpty()
            }
        }

        test("a search that a person asked for ends for single episodes") {
            ShowFixture().setUp().run {
                val rows = listOf("s1e1", "s1e2", "s2e1").map { item(it).copy(searchRequestedAt = now, searchRequestedBy = UserId("user")) }
                items.save(rows)
                val search = createReleaseSearch(ReleaseSearchId("asked"), version)
                    .copy(purpose = StoredSearchPurpose.WAITING, chosenBy = ChosenBy.SEARCH_NOW)
                stored.save(rows.take(2).map { it.key }, search, emptyList())
                stored.save(listOf(rows[2].key), search.copy(id = ReleaseSearchId("found"), chosenBy = ChosenBy.SERVER), emptyList())

                dao.forgetRequests(listOf(rows[0].key, rows[2].key))
                items.findAll().filter { it.searchRequestedAt != null }.map { it.metadataId } shouldBe listOf(rows[1].metadataId)
                stored.findAll().associate { it.id.value to it.itemIds } shouldBe
                    mapOf("asked" to listOf(rows[1].metadataId), "found" to listOf(rows[2].metadataId))
                dao.forgetRequests(listOf(rows[1].key))
                stored.findAll().map { it.id.value } shouldBe listOf("found")
            }
        }

        test("the time since when own files are replaced only changes when it's turned on, and never with something else") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val movie = library.addMovie("movie")
            dao.setReplacesOwnFiles(movie, true) shouldBe false
            dao.add(createWantedTitle(movie), createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)))

            suspend fun find() = dao.find(movie).shouldNotBeNull().title
            find().replacesOwnFilesAt.shouldBeNull()
            dao.setReplacesOwnFiles(movie, true, ACQUISITION_TIME) shouldBe true
            dao.setReplacesOwnFiles(movie, true, ACQUISITION_TIME + 1.days)
            val on = find()
            on.replacesOwnFiles shouldBe true
            on.replacesOwnFilesAt shouldBe ACQUISITION_TIME
            dao.setReplacesOwnFiles(movie, false, ACQUISITION_TIME + 2.days)
            // Read before that.
            dao.update(on.copy(numbering = ReleaseNumbering.ABSOLUTE)) shouldBe true
            find().run {
                numbering shouldBe ReleaseNumbering.ABSOLUTE
                replacesOwnFiles shouldBe false
                replacesOwnFilesAt.shouldBeNull()
            }
            dao.setReplacesOwnFiles(movie, true, ACQUISITION_TIME + 3.days)
            find().replacesOwnFilesAt shouldBe ACQUISITION_TIME + 3.days
        }

        test("movies and shows are found together") {
            ShowFixture().setUp().run {
                val movie = library.addMovie("movie", hasFile = false)
                dao.add(createWantedTitle(movie), createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)))
                dao.findAllWanted().map { it.title.metadataId }.toSet() shouldBe setOf(movie, version.metadataId)
                dao
                    .findAllWanted(ContentAccess(setOf(version.libraryId)))
                    .single()
                    .title.metadataId shouldBe version.metadataId
            }
        }

        test("the order of releases is stored for wanted shows only") {
            ShowFixture().setUp().run {
                val orders = ReleaseOrderDao(db)
                val places = listOf(OrderPlace(1, 1, MetadataId("show-s1e1")), OrderPlace(1, 2))
                val order = ReleaseOrderRow(version.metadataId, orderId = "official", places = places, loadedAt = now)
                orders.find(version.metadataId).shouldBeNull()
                orders.save(order) shouldBe true
                orders.save(order.copy(orderId = null)) shouldBe true
                orders.find(version.metadataId) shouldBe order.copy(orderId = null)
                dao.delete(version.metadataId)
                orders.find(version.metadataId).shouldBeNull()
                orders.save(order) shouldBe false
            }
        }

        test("a title with nothing but extras is new, one with a missing file isn't") {
            val library = TestLibrary(db)
            val dao = WantedTitleDao(db)
            val trailer = library.addMovie("trailer", hasFile = false)
            library.addExtra(trailer)
            val present = library.addMovie("present")
            val wanted = library.addMovie("wanted", hasFile = false)
            dao.add(createWantedTitle(wanted), createWantedVersion(wanted, library.addDirectory(MediaKind.MOVIE).libraryId))
            val ids = listOf(trailer, present, wanted)
            dao.findNew(ids) shouldBe setOf(trailer)
            db.execute("UPDATE media_link SET missing_since = 1")
            dao.findNew(ids) shouldBe setOf(trailer)
        }

        test("an episode without a length has the usual one of its show") {
            val library = TestLibrary(db)
            val movie = library.addMovie("movie", hasFile = false)
            val show = library.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            library.addShow("other", mapOf(1 to 1), hasFile = { _, _ -> false })
            val dao = WantedTitleDao(db)
            dao.findRuntimes(listOf(movie, show)) shouldBe mapOf(movie to 100.minutes)
            for ((id, runtime) in listOf("show" to 45.minutes, "show-s1e2" to 60.minutes)) {
                db
                    .update(METADATA)
                    .set(METADATA.RUNTIME, runtime)
                    .where(METADATA.ID.eq(MetadataId(id)))
                    .execute()
            }
            dao.findRuntimes(listOf(movie, show)) shouldBe mapOf(
                movie to 100.minutes,
                show to 45.minutes,
                MetadataId("show-s1e1") to 45.minutes,
                MetadataId("show-s1e2") to 60.minutes,
            )
            // Some providers say that for an unknown one.
            db
                .update(METADATA)
                .set(METADATA.RUNTIME, Duration.ZERO)
                .where(METADATA.ID.`in`(movie, MetadataId("show-s1e2")))
                .execute()
            dao.findRuntimes(listOf(movie, show)) shouldBe
                listOf("show", "show-s1e1", "show-s1e2").associate { MetadataId(it) to 45.minutes }
            dao.findRuntimes(emptyList()) shouldBe emptyMap()
        }
    })
