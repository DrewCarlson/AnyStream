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

import anystream.acquisition.automation.AutomationFixture
import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.ShowSimulation
import anystream.acquisition.automation.SiteRequestKind
import anystream.acquisition.automation.TimelineSite
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.db.BlockedReleaseDao
import anystream.db.ImportSourceDao
import anystream.db.SettingsDao
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.db.key
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.BlockedReleaseRow
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.ReleaseSearchRow
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.settings.ServerSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.jooq.DSLContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val LONG_AGO = START_OF_DAY - 100.days

private enum class TitleKind { MOVIE, SHOW }

/** An old movie, or an old season of a show with four episodes whose releases are packs. */
private class Subject(
    val kind: TitleKind,
    val base: AutomationFixture,
    val version: WantedVersionRow,
    val site: TimelineSite,
) {
    private var releaseCount = 0

    fun nameOf(group: String): String {
        val title = if (kind == TitleKind.MOVIE) "Quiet.River.2026" else "Quiet.Show.S01"
        return "$title.1080p.WEB-DL.x264-$group"
    }

    fun publish(group: String): String {
        val isMovie = kind == TitleKind.MOVIE
        val category = if (isMovie) ReleaseCategory.MOVIES else ReleaseCategory.SHOWS
        site.publish(nameOf(group), ++releaseCount, base.now, category) {
            if (!isMovie) sizeBytes = 4_000_000_000
        }
        return nameOf(group)
    }

    suspend fun items(): List<WantedItemRow> = base.itemDao.findByVersions(listOf(version.id))

    suspend fun change(change: (WantedItemRow) -> WantedItemRow) = base.itemDao.updateAll(version.id, change)

    suspend fun findStored(): ReleaseSearchRow? =
        base.storedDao
            .findAll()
            .also { it.size shouldBeLessThanOrEqualTo 1 }
            .singleOrNull()

    suspend fun stored(): ReleaseSearchRow = findStored().shouldNotBeNull()

    suspend fun findTitles(): List<String> = base.searchDao.findResults(stored().id).map { it.releaseTitle }

    /** Changes only this, as if it had been stored that way. */
    suspend fun store(change: (ReleaseSearchRow) -> ReleaseSearchRow) = restore(change(stored()))

    private suspend fun restore(search: ReleaseSearchRow) {
        base.storedDao.save(items().map { it.key }, search, base.searchDao.findResults(search.id))
    }

    /** What was suggested waits for the server or for a person, and can start now. */
    suspend fun wait(chosenBy: ChosenBy = ChosenBy.SERVER) {
        base.automation.setMode(AutomationMode.ON, includesMissing = true)
        store { it.copy(purpose = StoredSearchPurpose.WAITING, chosenBy = chosenBy, decideAt = base.now) }
    }

    suspend fun readFeed() {
        base.clock.advance(15.minutes)
        base.feeds.run()
    }

    /** Somebody accepts it and cancels the download, while it still waits. */
    suspend fun cancelWhileWaiting() {
        val search = stored()
        val results = base.searchDao.findResults(search.id)
        base.downloads.accept(search.id, base.tracking.everybody)
        val download = base.findDownloads().single()
        base.tracking.states
            .move(download.id, download.state, AcquisitionState.CANCELLED) { it.copy(finishedAt = base.now) }
            .shouldNotBeNull()
        base.storedDao.save(items().map { it.key }, search, results)
    }

    suspend fun block(title: String) =
        BlockedReleaseDao(base.db).add(
            BlockedReleaseRow(
                metadataId = version.metadataId,
                protocol = DownloadProtocol.TORRENT,
                releaseTitle = title,
                reason = AcquisitionReason.BY_USER,
                blockedAt = base.now,
            ),
        )
}

/** What is stored for a movie and for episodes, and what becomes of it later. Both go through the same steps, with a few differences. */
class WantedDecisionsTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun create(
            db: DSLContext,
            kind: TitleKind,
            availableAt: Instant? = LONG_AGO,
            hasLatest: Boolean = true,
        ): Subject {
            if (kind == TitleKind.MOVIE) {
                val base = AutomationFixture(db).setUp(AutomationMode.SUGGEST)
                return Subject(kind, base, base.addMovie(availableAt = availableAt), base.addSite(hasLatest = hasLatest))
            }
            val simulation = ShowSimulation(db).setUp(AutomationMode.SUGGEST)
            val site = simulation.addSite(hasLatest = hasLatest)
            val version = simulation.addShow("show", "Quiet Show", mapOf(1 to List(4) { availableAt }), includesMissing = true)
            val base = simulation.base
            base.showCheck.check(version.metadataId) shouldBe true
            base.onStep()
            return Subject(kind, base, version, site)
        }

        /** With a suggestion that has the releases of these [groups]. */
        suspend fun suggest(
            kind: TitleKind,
            vararg groups: String = arrayOf("GROUP"),
        ): Subject {
            val subject = create(db, kind)
            groups.forEach { subject.publish(it) }
            subject.base.feeds.run()
            subject.stored().purpose shouldBe StoredSearchPurpose.SUGGESTED
            subject.findTitles() shouldHaveSize groups.size
            return subject
        }

        for (kind in TitleKind.entries) {
            context("$kind") {
                test("what waits is downloaded, and nothing is stored anymore") {
                    suggest(kind).run {
                        wait()
                        base.downloads.run()
                        val download = base.findDownloads().single()
                        download.releaseTitle shouldBe nameOf("GROUP")
                        download.chosenBy shouldBe ChosenBy.SERVER
                        findStored().shouldBeNull()
                    }
                }

                val endings = mapOf<String, (WantedItemRow) -> WantedItemRow>(
                    "its file was deleted" to { it.copy(fileState = WantedFileState.GONE) },
                    "a person has restored its file" to { it.copy(keepsFile = true) },
                    "it isn't monitored anymore" to { it.copy(isMonitored = false) },
                )
                for ((name, change) in endings) {
                    test("what waits is forgotten when $name") {
                        suggest(kind).run {
                            wait()
                            change(change)
                            base.downloads.run()
                            findStored().shouldBeNull()
                            base.findDownloads().shouldBeEmpty()
                        }
                    }
                }

                test("what waits is only suggested when nothing may start by itself anymore") {
                    suggest(kind).run {
                        wait()
                        val before = stored()
                        base.automation.setMode(AutomationMode.SUGGEST, includesMissing = false)
                        base.downloads.run()
                        stored() shouldBe before.copy(purpose = StoredSearchPurpose.SUGGESTED, decideAt = null)
                        base.findDownloads().shouldBeEmpty()
                    }
                }

                test("what waits is left alone during a pause, unless a person has asked for it") {
                    suggest(kind).run {
                        wait()
                        val before = stored()
                        base.automation.pause(null, null)
                        change { it.copy(fileState = WantedFileState.GONE) }
                        base.downloads.run()
                        stored() shouldBe before
                        change { it.copy(fileState = WantedFileState.NONE) }
                        store { it.copy(chosenBy = ChosenBy.SEARCH_NOW) }
                        base.downloads.run()
                        base.findDownloads().single().chosenBy shouldBe ChosenBy.SEARCH_NOW
                    }
                }

                test("what has waited for a day is searched again, by the plan or for the person who asked for it") {
                    suggest(kind).run {
                        wait()
                        change { it.copy(nextSearchAt = base.now + 20.days) }
                        base.clock.advance(1.days)
                        base.downloads.run()
                        items().forEach {
                            it.nextSearchAt shouldBe base.now
                            it.searchRequestedAt.shouldBeNull()
                        }
                        stored().run {
                            purpose shouldBe StoredSearchPurpose.WAITING
                            decideAt shouldBe base.now + 1.hours
                        }

                        change { it.copy(nextSearchAt = null) }
                        val userId = UserId("person")
                        val foundAt = stored().foundAt
                        store { it.copy(chosenBy = ChosenBy.SEARCH_NOW, userId = userId, decideAt = base.now) }
                        base.downloads.run()
                        items().forEach {
                            it.nextSearchAt.shouldBeNull()
                            it.searchRequestedAt shouldBe foundAt
                            it.searchRequestedBy shouldBe userId
                        }
                        base.findDownloads().shouldBeEmpty()
                    }
                }

                test("what waits is forgotten when its site is off, but a suggestion stays") {
                    suggest(kind).run {
                        db.execute("UPDATE release_provider SET is_enabled = 0")
                        base.restart()
                        base.downloads.check()
                        stored().purpose shouldBe StoredSearchPurpose.SUGGESTED
                        wait()
                        base.downloads.run()
                        findStored().shouldBeNull()
                    }
                }

                test("what waits is looked at early when something has happened to its file, unless its site is off") {
                    suggest(kind).run {
                        wait()
                        base.downloads.check()
                        stored()
                        change { it.copy(keepsFile = true, fileState = WantedFileState.BELOW_TARGET) }
                        db.execute("UPDATE release_provider SET is_enabled = 0")
                        base.restart()
                        base.downloads.check()
                        stored().purpose shouldBe StoredSearchPurpose.WAITING
                        db.execute("UPDATE release_provider SET is_enabled = 1")
                        base.restart()
                        base.downloads.check()
                        findStored().shouldBeNull()
                    }
                }

                test("releases that are gone are forgotten, and those of a broken site are tried again later") {
                    suggest(kind, "FIRST", "SECOND").run {
                        wait()
                        site.beforeAnswer = {
                            if (it.kind == SiteRequestKind.OPEN) site.problem = ReleaseProviderProblem.UNREACHABLE
                        }
                        base.downloads.run()
                        findTitles() shouldHaveSize 2
                        stored().purpose shouldBe StoredSearchPurpose.WAITING
                        stored().decideAt shouldBe base.now + 1.hours

                        base.clock.advance(3.hours)
                        base.restart()
                        site.beforeAnswer = {
                            if (it.kind == SiteRequestKind.OPEN) site.problem = ReleaseProviderProblem.NOT_FOUND
                        }
                        base.downloads.run()
                        findStored().shouldBeNull()
                        base.findDownloads().shouldBeEmpty()
                    }
                }

                test("what is stored is forgotten after two weeks, or when the clock was wrong") {
                    suggest(kind).run {
                        base.clock.advance(14.days - 1.minutes)
                        base.downloads.check()
                        stored()
                        wait()
                        base.clock.advance(1.minutes)
                        base.downloads.check()
                        findStored().shouldBeNull()

                        publish("LATER")
                        base.automation.setMode(AutomationMode.SUGGEST, includesMissing = false)
                        readFeed()
                        store { it.copy(foundAt = base.now + 1.minutes) }
                        base.downloads.check()
                        findStored().shouldBeNull()
                    }
                }

                test("what waits until a time that can't be right is decided about now") {
                    suggest(kind).run {
                        wait()
                        for (time in listOf(null, base.now + 32.days)) {
                            store { it.copy(decideAt = time) }
                            base.downloads.check()
                            stored().decideAt shouldBe base.now
                        }
                        store { it.copy(decideAt = base.now + 30.days) }
                        base.downloads.check()
                        stored().decideAt shouldBe base.now + 30.days
                    }
                }

                test("the next release is shown when the first one isn't possible anymore") {
                    suggest(kind, "FIRST", "SECOND", "THIRD").run {
                        val before = stored()
                        val (first, second, third) = findTitles()
                        block(third)
                        base.downloads.check()
                        // It's looked at when it's its turn.
                        stored() shouldBe before
                        findTitles() shouldBe listOf(first, second, third)

                        block(first)
                        base.downloads.check()
                        findTitles() shouldBe listOf(second)
                        stored().run {
                            id shouldNotBe before.id
                            copy(id = before.id) shouldBe before
                        }

                        block(second)
                        base.downloads.check()
                        findStored().shouldBeNull()
                    }
                }

                test("a newer release joins those that wait, also for the person who asked for them") {
                    suggest(kind).run {
                        wait(ChosenBy.SEARCH_NOW)
                        val before = stored()
                        publish("LATER")
                        base.tracking.libraryDisk.freeBytes = 0
                        readFeed()
                        findTitles().toSet() shouldBe setOf(nameOf("GROUP"), nameOf("LATER"))
                        stored().run {
                            chosenBy shouldBe ChosenBy.SEARCH_NOW
                            purpose shouldBe StoredSearchPurpose.WAITING
                            searchedAt shouldBe before.searchedAt
                            foundAt shouldBe before.foundAt
                            decideAt shouldBe base.now + 10.minutes
                        }
                    }
                }

                test("a newer release takes the place of those that have waited for a day") {
                    suggest(kind).run {
                        wait(ChosenBy.SEARCH_NOW)
                        val before = stored()
                        base.clock.advance(1.days)
                        publish("LATER")
                        base.tracking.libraryDisk.freeBytes = 0
                        readFeed()
                        findTitles() shouldBe listOf(nameOf("LATER"))
                        stored().run {
                            chosenBy shouldBe ChosenBy.SERVER
                            searchedAt shouldBe base.now
                            foundAt shouldBe before.foundAt
                        }
                    }
                }

                test("an old suggestion keeps its releases when a newer one appears, but they aren't downloaded") {
                    suggest(kind).run {
                        val before = stored()
                        base.clock.advance(2.days)
                        publish("LATER")
                        readFeed()
                        findTitles().toSet() shouldBe setOf(nameOf("GROUP"), nameOf("LATER"))
                        stored().searchedAt shouldBe before.searchedAt
                        stored().foundAt shouldBe before.foundAt

                        base.clock.advance(2.days)
                        base.automation.setMode(AutomationMode.ON, includesMissing = true)
                        publish("LAST")
                        readFeed()
                        base.findDownloaded() shouldBe listOf(nameOf("LAST"))
                    }
                }

                test("a search without a good release only ends what has waited for a day") {
                    suggest(kind).run {
                        site.remove(nameOf("GROUP"))

                        suspend fun search() {
                            change { it.copy(nextSearchAt = base.now) }
                            while (base.planner.run()) Unit
                        }
                        base.clock.advance(2.days)
                        base.automation.setMode(AutomationMode.ON, includesMissing = true)
                        store { it.copy(purpose = StoredSearchPurpose.SUGGESTED, decideAt = null) }
                        search()
                        stored().purpose shouldBe StoredSearchPurpose.SUGGESTED

                        store {
                            it.copy(
                                purpose = StoredSearchPurpose.WAITING,
                                searchedAt = base.now - 23.hours,
                                decideAt = base.now + 1.hours,
                            )
                        }
                        search()
                        stored().purpose shouldBe StoredSearchPurpose.WAITING
                        base.clock.advance(1.hours - 1.minutes)
                        search()
                        stored()
                        store { it.copy(searchedAt = base.now - 1.days, decideAt = base.now + 1.hours) }
                        search()
                        findStored().shouldBeNull()
                        base.findDownloads().shouldBeEmpty()
                    }
                }

                test("what a person asked for goes on when nothing starts by itself") {
                    create(db, kind, hasLatest = false).run {
                        publish("GROUP")
                        base.automation.setMode(AutomationMode.OFF, includesMissing = false)
                        base.planner.searchNow(items().map { it.key }, base.tracking.everybody, ignoresDate = false, isNamed = false)
                        while (base.planner.run()) Unit
                        base.findDownloads().single().run {
                            chosenBy shouldBe ChosenBy.SEARCH_NOW
                            releaseTitle shouldBe nameOf("GROUP")
                        }
                    }
                }

                test("a request that has ended while the sites were asked doesn't start anything") {
                    create(db, kind, hasLatest = false).run {
                        publish("GROUP")
                        base.planner.searchNow(items().map { it.key }, base.tracking.everybody, ignoresDate = false, isNamed = false)
                        site.beforeAnswer = {
                            if (it.kind == SiteRequestKind.SEARCH) change { item -> item.copy(searchRequestedAt = null) }
                        }
                        base.planner.run() shouldBe true
                        base.findDownloads().shouldBeEmpty()
                        stored().purpose shouldBe StoredSearchPurpose.SUGGESTED
                        stored().chosenBy shouldBe ChosenBy.SERVER
                    }
                }

                test("what was cancelled is suggested without another search, also when it has waited for a day") {
                    suggest(kind, "FIRST", "SECOND").run {
                        cancelWhileWaiting()
                        wait()
                        change { it.copy(nextSearchAt = null) }
                        base.clock.advance(1.days)
                        base.downloads.run()
                        stored().purpose shouldBe StoredSearchPurpose.SUGGESTED
                        items().forEach {
                            it.suggestsBecause shouldBe SuggestReason.CANCELLED
                            it.nextSearchAt.shouldBeNull()
                        }
                        base.findDownloads() shouldHaveSize 1
                    }
                }

                test("what a person has searched stays suggested without monitoring, and what the server has found doesn't") {
                    suggest(kind).run {
                        store { it.copy(chosenBy = ChosenBy.SEARCH_NOW) }
                        change { it.copy(isMonitored = false) }
                        db.execute("UPDATE wanted_version SET is_monitored = 0")
                        base.downloads.check()
                        stored()
                        store { it.copy(chosenBy = ChosenBy.SERVER) }
                        base.downloads.check()
                        findStored().shouldBeNull()
                        base.findDownloads().shouldBeEmpty()
                    }
                }

                test("what is too old stays when a pause has begun during its search") {
                    suggest(kind).run {
                        site.remove(nameOf("GROUP"))
                        wait()
                        store { it.copy(searchedAt = base.now - 1.days, decideAt = base.now + 1.hours) }
                        change { it.copy(nextSearchAt = base.now) }
                        site.beforeAnswer = { if (it.kind == SiteRequestKind.SEARCH) base.automation.pause(null, null) }
                        base.planner.run() shouldBe true
                        stored()
                    }
                }

                test("a suggestion stays while its title isn't there, until its site is on again") {
                    suggest(kind).run {
                        base.tracking.titles.remove(version.metadataId)
                        db.execute("UPDATE release_provider SET is_enabled = 0")
                        base.restart()
                        base.downloads.check()
                        stored().purpose shouldBe StoredSearchPurpose.SUGGESTED
                        db.execute("UPDATE release_provider SET is_enabled = 1")
                        base.restart()
                        base.downloads.check()
                        findStored().shouldBeNull()
                    }
                }
            }
        }

        // From here on, movies and shows differ.

        for ((kind, expected) in listOf(TitleKind.MOVIE to StoredSearchPurpose.SUGGESTED, TitleKind.SHOW to null)) {
            test("$kind: what waits when another program manages it and its file was deleted is now $expected") {
                suggest(kind).run {
                    val source = createImportSource()
                    ImportSourceDao(db).save(source)
                    wait()
                    db.execute("UPDATE wanted_version SET managed_by = ? WHERE id = ?", source.id.value, version.id.value)
                    change { it.copy(fileState = WantedFileState.GONE) }
                    base.downloads.run()
                    findStored()?.purpose shouldBe expected
                    base.findDownloads().shouldBeEmpty()
                }
            }
        }

        test("episodes that aren't wanted anymore leave the others, which are downloaded") {
            suggest(TitleKind.SHOW).run {
                wait()
                val gone = items().first()
                base.itemDao.update(version.id, gone.metadataId) { it.copy(fileState = WantedFileState.GONE) }
                base.downloads.run()
                val download = base.findDownloads().single()
                base.tracking.dao
                    .findItems(download.id)
                    .map { it.metadataId }
                    .toSet() shouldBe items().map { it.metadataId }.toSet() - gone.metadataId
                findStored().shouldBeNull()
            }
        }

        test("without a date, a release is suggested for episodes and not for a movie") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val movie = base.addMovie(availableAt = null)
                val show = addShow("show", "Quiet Show", mapOf(1 to listOf(LONG_AGO, null)))
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-GROUP", 1)
                site.publishShow(show, "S01E02")
                base.feeds.run()
                findSuggested(show) shouldBe setOf("s1e2")
                base.findStored(movie).shouldBeNull()
                base.findDownloads().shouldBeEmpty()
            }
        }

        test("a pack takes as much of an hour as a movie, and an episode a quarter") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val pack = addShow("pack", "Small Show", mapOf(1 to List(2) { LONG_AGO }), includesMissing = true)
                val single = addShow("single", "Single Show", mapOf(1 to List(6) { LONG_AGO }), includesMissing = true)
                base.addMovie(availableAt = LONG_AGO)
                for (show in listOf(pack, single)) base.showCheck.check(show.metadataId) shouldBe true
                base.onStep()
                SettingsDao(db).run {
                    createSettings(ServerSettings.all)
                    save(mapOf(ServerSettings.AutomaticDownloadsAtOnce.key to "10"))
                }

                suspend fun read() {
                    base.clock.advance(15.minutes)
                    base.feeds.run()
                }
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-GROUP", 1)
                read()
                site.publishShow(single, "S01E01")
                read()
                base.findDownloads() shouldHaveSize 2
                site.publishShow(pack, "S01", episodes = 2)
                read()
                findDownloads(pack).shouldBeEmpty()
                base.storedDao.findAll().single().run {
                    versionId shouldBe pack.id
                    purpose shouldBe StoredSearchPurpose.WAITING
                }
                site.publishShow(single, "S01E02")
                read()
                findDownloads(single) shouldHaveSize 2
                base.clock.advance(16.minutes)
                base.downloads.run()
                findDownloads(pack) shouldHaveSize 1
            }
        }

        test("what a person asked for gets a free place first, then what is new") {
            ShowSimulation(db).setUp(AutomationMode.SUGGEST).run {
                hasRequests = true
                val site = addSite()
                val old = base.addMovie("old", "Old Movie", availableAt = LONG_AGO)
                val asked = base.addMovie("asked", "Asked Movie", availableAt = LONG_AGO)
                val show = addShow("show", "Quiet Show", mapOf(1 to listOf(START_OF_DAY - 1.days)), includesMissing = true)
                base.showCheck.check(show.metadataId) shouldBe true
                base.onStep()
                site.publish("Old.Movie.2026.1080p.WEB-DL.x264-GROUP", 1)
                site.publish("Asked.Movie.2026.1080p.WEB-DL.x264-GROUP", 2)
                site.publishShow(show, "S01E01")
                base.feeds.run()
                base.automation.setMode(AutomationMode.ON, includesMissing = true)
                val versions = listOf(old, show, asked)
                val searches = base.storedDao.findAll().associateBy { it.versionId }
                versions.forEachIndexed { index, version ->
                    val search = searches.getValue(version.id).copy(
                        purpose = StoredSearchPurpose.WAITING,
                        chosenBy = if (version == asked) ChosenBy.SEARCH_NOW else ChosenBy.SERVER,
                        decideAt = now - 10.minutes + index.minutes,
                    )
                    base.storedDao.save(
                        base.itemDao.findByVersions(listOf(version.id)).map { it.key },
                        search,
                        base.searchDao.findResults(search.id),
                    )
                }
                SettingsDao(db).createSettings(ServerSettings.all)
                for ((places, expected) in listOf(1 to setOf(asked), 2 to setOf(asked, show), 3 to versions.toSet())) {
                    SettingsDao(db).save(mapOf(ServerSettings.AutomaticDownloadsAtOnce.key to "$places"))
                    base.downloads.run()
                    base.findDownloads().map { it.versionId }.toSet() shouldBe expected.map { it.id }.toSet()
                }
            }
        }
    })
