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
package anystream.acquisition.search

import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.tracking.MOVIE
import anystream.acquisition.tracking.magnet
import anystream.acquisition.tracking.targetOf
import anystream.db.ImportSourceDao
import anystream.db.StoredReleaseDao
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createImportSource
import anystream.db.createReleaseSearch
import anystream.db.createReleaseSearchResult
import anystream.db.key
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.RequestPurpose
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.time.Duration.Companion.hours

private const val GB = 1_000_000_000L
private val STORED = ReleaseSearchId("stored")

/** A movie that the server wants, with two releases on one site. */
private class StarterFixture(
    private val db: DSLContext,
) {
    val base = SearchFixture(db)
    val site = FakeSite("site").has(match("${MOVIE}1", 1) { seeders = 90 }, match("${MOVIE}2", 2) { seeders = 50 })
    lateinit var version: WantedVersionRow

    suspend fun setUp(): StarterFixture {
        base.setUp()
        base.sites.add(site)
        version = base.tracking.addWantedMovie()
        return this
    }

    suspend fun findReleases(chosenBy: ChosenBy = ChosenBy.SERVER): List<SearchedRelease> =
        base.searchAll(ReleaseSearchRequest(targetOf("movie"), chosenBy = chosenBy, purpose = RequestPurpose.PLANNED)).releases

    suspend fun store(purpose: StoredSearchPurpose = StoredSearchPurpose.SUGGESTED) {
        val search = createReleaseSearch(STORED, version).copy(purpose = purpose, foundAt = base.clock.now() - 5.hours)
        StoredReleaseDao(db).save(listOf(item().key), search, listOf(createReleaseSearchResult(STORED, 1))) shouldBe true
    }

    fun requestOf(
        releases: List<SearchedRelease>,
        chosenBy: ChosenBy = ChosenBy.SERVER,
        storedSearchId: ReleaseSearchId? = null,
    ) = StartRequest(
        release = releases.first(),
        others = releases.drop(1),
        target = targetOf("movie"),
        chosenBy = chosenBy,
        start = AcquisitionStart.PLANNED_SEARCH,
        userId = null,
        storedSearchId = storedSearchId,
        searchedAt = base.clock.now(),
    )

    suspend fun start(
        chosenBy: ChosenBy = ChosenBy.SERVER,
        storedSearchId: ReleaseSearchId? = null,
        releases: List<SearchedRelease>? = null,
    ): StartResult = base.starter.start(requestOf(releases ?: findReleases(chosenBy), chosenBy, storedSearchId))

    suspend fun item(): WantedItemRow =
        base.tracking.itemDao
            .find(version.id, version.metadataId)
            .shouldNotBeNull()

    suspend fun downloads() =
        base.tracking.dao
            .findEntries(ContentAccess.All, AcquisitionState.entries.toSet())
            .map { it.acquisition }
}

private fun StartResult.reasons() = shouldBeInstanceOf<StartResult.Refused>().release.refusals.map { it.reason }

class ReleaseStarterTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun create() = StarterFixture(db).setUp()

        test("the best release is downloaded, and the others can take its place") {
            with(create()) {
                store(StoredSearchPurpose.WAITING)
                val id = start(storedSearchId = STORED).shouldBeInstanceOf<StartResult.Started>().id
                val row = base.tracking.row(id)
                row.infoHash shouldBe hash(1)
                row.startedBy shouldBe AcquisitionStart.PLANNED_SEARCH
                row.chosenBy shouldBe ChosenBy.SERVER
                row.versionId shouldBe version.id
                val search = base.searchDao.find(row.searchId.shouldNotBeNull()).shouldNotBeNull()
                search.purpose shouldBe StoredSearchPurpose.USED
                search.chosenBy shouldBe ChosenBy.SERVER
                // Kept from what was stored, as it decides how long is waited.
                search.foundAt shouldBe base.clock.now() - 5.hours
                base.searchDao.findResults(search.id).map { it.infoHash } shouldContainExactly listOf(hash(2))
                item().storedSearchId.shouldBeNull()
                base.searchDao.find(STORED).shouldBeNull()
            }
        }

        test("what was stored is gone before the download is added") {
            with(create()) {
                store()
                // A server that stops between both leaves this behind.
                db.execute("CREATE TABLE seen (stored INTEGER, used INTEGER)")
                db.execute(
                    """CREATE TRIGGER look BEFORE INSERT ON acquisition BEGIN INSERT INTO seen SELECT
                    (SELECT count(*) FROM wanted_item WHERE stored_search_id IS NOT NULL),
                    (SELECT count(*) FROM release_search); END""",
                )
                start(storedSearchId = STORED).shouldBeInstanceOf<StartResult.Started>()
                db
                    .fetch(
                        "SELECT stored, used FROM seen",
                    ).map { it.get(0, Int::class.java) to it.get(1, Int::class.java) } shouldContainExactly
                    listOf(0 to 1)
            }
        }

        test("a search without its download starts nothing after a crash") {
            with(create()) {
                val search = createReleaseSearch(STORED, version).copy(chosenBy = ChosenBy.SERVER)
                base.searchDao.save(search, listOf(createReleaseSearchResult(STORED, 1)))
                base.restart()
                base.next.run()
                downloads().shouldBeEmpty()
            }
        }

        test("a download that was added is the only one after a crash") {
            with(create()) {
                val releases = findReleases()
                start(releases = releases).shouldBeInstanceOf<StartResult.Started>()
                base.restart()
                start(releases = releases).reasons() shouldContain RefusalReason.ALREADY_DOWNLOADING
                start(releases = releases.reversed()).reasons() shouldContain RefusalReason.ALREADY_DOWNLOADING
                base.next.run()
                downloads().size shouldBe 1
            }
        }

        test("what was stored comes back when the download can't be added") {
            with(create()) {
                store()
                db.execute("CREATE TRIGGER refuse BEFORE INSERT ON acquisition BEGIN SELECT RAISE(ABORT, 'refused'); END")
                shouldThrowAny { start(storedSearchId = STORED) }
                downloads().shouldBeEmpty()
                item().storedSearchId shouldBe STORED
                base.searchDao.find(STORED)?.purpose shouldBe StoredSearchPurpose.SUGGESTED
                base.searchDao.findResults(STORED).size shouldBe 1
                db.fetchValue("SELECT count(*) FROM release_search") shouldBe 1
            }
        }

        test("nothing is loaded without a client") {
            with(create()) {
                store()
                val releases = findReleases()
                base.tracking.deleteClient(DownloadClientId("torrents"))
                start(storedSearchId = STORED, releases = releases).reasons() shouldContain RefusalReason.NO_CLIENT
                site.opened.shouldBeEmpty()
                item().storedSearchId shouldBe STORED
            }
        }

        test("an obstacle is asked for again after the release was loaded") {
            with(create()) {
                store()
                site.load = {
                    base.gate.obstacle = StartObstacle.STOPPED
                    magnet(it.infoHash!!)
                }
                val result = start(storedSearchId = STORED).shouldBeInstanceOf<StartResult.Obstacle>()
                result.obstacle shouldBe StartObstacle.STOPPED
                site.opened.size shouldBe 1
                // The next time, nothing is loaded for it.
                start(storedSearchId = STORED).shouldBeInstanceOf<StartResult.Obstacle>()
                site.opened.size shouldBe 1
                downloads().shouldBeEmpty()
                item().storedSearchId shouldBe STORED
                // It only holds back the server.
                site.load = { magnet(it.infoHash!!) }
                start(ChosenBy.SEARCH_NOW, STORED).shouldBeInstanceOf<StartResult.Started>()
            }
        }

        test("something that was chosen while the release was loaded is enough") {
            with(create()) {
                site.load = {
                    if (site.opened.size == 1) {
                        base.tracking.queue.add(magnet(hash(9)), null, targetOf("movie"), base.tracking.everybody)
                    }
                    magnet(it.infoHash!!)
                }
                start().reasons() shouldContain RefusalReason.ALREADY_DOWNLOADING
                downloads().map { it.infoHash } shouldContainExactly listOf(hash(9))
            }
        }

        test("a release that its site doesn't have anymore") {
            with(create()) {
                store()
                site.load = { throw siteError(ReleaseProviderProblem.NOT_FOUND) }
                start(storedSearchId = STORED).shouldBeInstanceOf<StartResult.NotLoaded>().problem shouldBe ProviderProblem.NOT_FOUND
                item().storedSearchId shouldBe STORED
            }
        }

        test("another program that takes care of the movie by now stops everybody") {
            with(create()) {
                val releases = findReleases()
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                db.execute("UPDATE wanted_version SET managed_by = ?", source.id.value)
                start(releases = releases).reasons() shouldContain RefusalReason.MANAGED_ELSEWHERE
                start(ChosenBy.SEARCH_NOW, releases = releases).reasons() shouldContain RefusalReason.MANAGED_ELSEWHERE
                site.opened.shouldBeEmpty()
            }
        }

        test("a file that is gone starts nothing, also not from a stored suggestion") {
            with(create()) {
                store()
                base.tracking.itemDao.update(version.id, version.metadataId) { it.copy(fileState = WantedFileState.GONE) }
                start(storedSearchId = STORED).reasons() shouldContain RefusalReason.FILE_GONE
                site.opened.shouldBeEmpty()
                item().storedSearchId shouldBe STORED
            }
        }

        for (chosenBy in listOf(ChosenBy.SERVER, ChosenBy.SEARCH_NOW)) {
            context("chosen by $chosenBy") {
                test("a library that isn't connected starts nothing") {
                    with(create()) {
                        store()
                        base.tracking.files.isConnected = false
                        start(chosenBy, STORED).reasons() shouldContain RefusalReason.LIBRARY_DISCONNECTED
                        site.opened.shouldBeEmpty()
                    }
                }

                test("a file of the movie on a disk that is away starts nothing") {
                    with(create()) {
                        base.tracking.writeLibraryFile("a movie", base.tracking.fs.getPath("/movie/movie.mkv"))
                        base.tracking.registerFile("/movie/movie.mkv")
                        db.execute("UPDATE media_link SET missing_since = 1")
                        base.tracking.files.disconnected
                            .add(base.tracking.fs.getPath("/movie/movie.mkv"))
                        start(chosenBy).reasons() shouldContain RefusalReason.LIBRARY_DISCONNECTED
                        site.opened.shouldBeEmpty()
                        base.tracking.files.disconnected
                            .clear()
                        start(chosenBy).shouldBeInstanceOf<StartResult.Started>()
                    }
                }

                test("downloads that still have to be copied need their space") {
                    with(create()) {
                        val tracking = base.tracking
                        tracking.libraryDisk.freeBytes = 121 * GB
                        repeat(5) { index ->
                            val id = MetadataId("other$index")
                            tracking.addMovie(id.value, title = "Other $index")
                            val row = createAcquisition("copy$index", id, version.libraryId, AcquisitionState.IMPORTING, hash(100 + index))
                            tracking.dao.insert(row.copy(sizeBytes = 20 * GB), listOf(id)) shouldBe true
                        }
                        // 1 GB is left of what isn't kept free, and the release has 2.
                        val releases = findReleases(chosenBy)
                        start(chosenBy, releases = releases).reasons() shouldContain RefusalReason.NOT_ENOUGH_SPACE
                        tracking.libraryDisk.freeBytes = 123 * GB
                        start(chosenBy, releases = releases).shouldBeInstanceOf<StartResult.Started>()
                    }
                }

                test("a release that was downloaded before isn't taken again until a person wants that") {
                    with(create()) {
                        val first = start(chosenBy).shouldBeInstanceOf<StartResult.Started>().id
                        base.tracking.states.move(first, AcquisitionState.SENDING, AcquisitionState.CANCELLED, AcquisitionReason.BY_USER)
                        base.clock.advance(1.hours)
                        val releases = findReleases(chosenBy).sortedBy {
                            it.locations
                                .first()
                                .match.infoHash
                        }
                        start(chosenBy, releases = releases).reasons() shouldContain RefusalReason.ALREADY_DOWNLOADED
                        base.tracking.itemDao.update(version.id, version.metadataId) {
                            it.copy(releasesResetAt = base.clock.now(), attemptsResetAt = base.clock.now())
                        }
                        start(chosenBy, releases = releases).shouldBeInstanceOf<StartResult.Started>()
                    }
                }
            }
        }
    })
