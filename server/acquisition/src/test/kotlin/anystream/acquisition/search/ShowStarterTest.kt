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

import anystream.acquisition.decision.GB
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.release.EpisodeNumbers
import anystream.acquisition.release.NumberedEpisode
import anystream.acquisition.release.NumberedOrder
import anystream.acquisition.tracking.magnet
import anystream.acquisition.tracking.targetOf
import anystream.db.StoredReleaseDao
import anystream.db.bindTestDatabase
import anystream.db.createReleaseSearch
import anystream.db.createReleaseSearchResult
import anystream.db.key
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private val STORED = ReleaseSearchId("stored")

private fun nameOf(episodes: String) = "Dark.Harbor.$episodes.1080p.WEB-DL.x264-GROUP"

private fun id(episode: Int) = MetadataId("show-s1e$episode")

/** A show that the server wants, with [count] episodes in its only season. */
private class ShowFixture(
    private val db: DSLContext,
    private val count: Int = 4,
) {
    val base = SearchFixture(db)
    val tracking = base.tracking
    val site = FakeSite("site")
    lateinit var version: WantedVersionRow

    suspend fun setUp(): ShowFixture {
        base.setUp()
        base.sites.add(site)
        site.has(pack(1), pack(2))
        version = tracking.addWantedShow(count)
        return this
    }

    /** One with a lower [number] is better. */
    fun pack(number: Int) =
        match(nameOf("S01") + number, number) {
            sizeBytes = count * GB
            seeders = 100 - number
        }

    suspend fun start(
        vararg episodes: Int,
        chosenBy: ChosenBy = ChosenBy.SERVER,
        storedSearchId: ReleaseSearchId? = null,
    ): StartResult {
        val target = targetOf("show", *episodes.map { id(it).value }.toTypedArray())
        val releases = base.searchAll(ReleaseSearchRequest(target, chosenBy = chosenBy)).releases
        val request = StartRequest(
            release = releases.first(),
            others = releases.drop(1),
            target = target,
            chosenBy = chosenBy,
            start = AcquisitionStart.PLANNED_SEARCH,
            userId = null,
            storedSearchId = storedSearchId,
            searchedAt = base.clock.now(),
        )
        return base.starter.start(request)
    }

    suspend fun started(vararg episodes: Int): AcquisitionId = start(*episodes).shouldBeInstanceOf<StartResult.Started>().id

    suspend fun change(
        episode: Int,
        change: (WantedItemRow) -> WantedItemRow,
    ) {
        tracking.itemDao.update(version.id, id(episode), change).shouldNotBeNull()
    }

    suspend fun item(episode: Int): WantedItemRow = tracking.itemDao.find(version.id, id(episode)).shouldNotBeNull()

    suspend fun itemsOf(id: AcquisitionId): List<MetadataId> = tracking.dao.findItems(id).map { it.metadataId }

    suspend fun downloads() = tracking.dao.findEntries(ContentAccess.All, AcquisitionState.entries.toSet()).map { it.acquisition }

    /** A suggestion for all episodes. */
    suspend fun store() {
        val search = createReleaseSearch(STORED, version).copy(
            itemIds = (1..count).map(::id),
            purpose = StoredSearchPurpose.SUGGESTED,
            chosenBy = ChosenBy.SERVER,
        )
        val items = (1..count).map { item(it).key }
        StoredReleaseDao(db).save(items, search, listOf(createReleaseSearchResult(STORED, 1))) shouldBe true
    }
}

private fun change(
    name: String,
    prepare: suspend ShowFixture.(episode: Int) -> Unit,
) = name to prepare

/** As if the episode was removed from the metadata. */
private fun ImportTitle.without(episode: MetadataId): ImportTitle {
    val left = episodes.filter { it.id != episode }
    return ImportTitle(
        id = id,
        kind = kind,
        title = title,
        runtime = runtime,
        episodes = left,
        numbers = EpisodeNumbers(listOf(NumberedOrder("default", left.map { NumberedEpisode(it.id, it.season, it.number) }))),
    )
}

private fun StartResult.reasons() = shouldBeInstanceOf<StartResult.Refused>().release.refusals.map { it.reason }

class ShowStarterTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun create(count: Int = 4) = ShowFixture(db, count).setUp()

        context("a pack leaves out") {
            // The first ones stay needed.
            val changes = listOf(
                change("a deleted episode") { episode -> change(episode) { it.copy(fileState = WantedFileState.GONE) } },
                change("a kept file") { episode -> change(episode) { it.copy(keepsFile = true) } },
                change("an episode that isn't monitored") { episode -> change(episode) { it.copy(isMonitored = false) } },
                change("an episode that the server knows nothing about") { episode ->
                    db.execute("DELETE FROM wanted_item WHERE metadata_id = ?", id(episode).value)
                },
                change("an episode whose file nobody knows") { episode ->
                    tracking.writeLibraryFile("a video", tracking.fs.getPath("/tv/Dark Harbor/Season 01/Dark.Harbor.S01E0$episode.mkv"))
                },
                change("an episode with a file that belongs to no version") { episode ->
                    val release = tracking.releaseOf(version, nameOf("S01E0$episode").replace("1080p", "720p"))
                    tracking.registerEpisodes("/tv/Dark Harbor/Season 01/Own $episode.mkv", id(episode).value, release = release)
                    tracking.registerEpisodes("/tv/Dark Harbor/Season 01/Other $episode.mkv", id(episode).value)
                },
                change("an episode that is loading") { episode ->
                    val target = targetOf("show", id(episode).value)
                    tracking.queue.add(magnet(hash(90 + episode)), nameOf("S01E0$episode"), target, tracking.everybody)
                },
            )

            for ((name, prepare) in changes) {
                for (isSearched in listOf(true, false)) {
                    test("$name, searched: $isSearched") {
                        with(create()) {
                            prepare(this, 4)
                            val download = if (isSearched) started(1, 2, 3, 4) else started(1, 2)
                            itemsOf(download) shouldContainExactlyInAnyOrder listOf(id(1), id(2), id(3))
                        }
                    }
                }
            }

            test("all of them together") {
                with(create(count = 14)) {
                    changes.forEachIndexed { index, (_, prepare) -> prepare(this, index + 1) }
                    itemsOf(started(8, 9)) shouldContainExactlyInAnyOrder (8..14).map(::id)
                }
            }
        }

        for (chosenBy in listOf(ChosenBy.SERVER, ChosenBy.SEARCH_NOW)) {
            test("one file with a deleted episode isn't downloaded at all, for $chosenBy") {
                with(create()) {
                    site.has(match(nameOf("S01E01E02"), 1))
                    change(2) { it.copy(fileState = WantedFileState.GONE) }
                    start(1, chosenBy = chosenBy).reasons() shouldContain RefusalReason.FILE_GONE
                    downloads().shouldBeEmpty()
                }
            }
        }

        test("a new release of one episode never takes the place of a file with two") {
            with(create()) {
                val release = tracking.releaseOf(version, nameOf("S01E01E02").replace("1080p", "720p"))
                tracking.registerEpisodes("/tv/Dark Harbor/Season 01/both.mkv", id(1).value, id(2).value, release = release)
                site.has(match(nameOf("S01E01"), 1))
                start(1).reasons() shouldContain RefusalReason.FILE_HAS_MORE_EPISODES
            }
        }

        test("a pack that was used before only comes back for what it left out") {
            with(create()) {
                site.has(pack(1))
                for (episode in 3..4) change(episode) { it.copy(isMonitored = false) }
                val first = started(1, 2)
                itemsOf(first) shouldContainExactlyInAnyOrder listOf(id(1), id(2))
                tracking.dao.setItemState(first, listOf(id(1), id(2)), AcquisitionItemState.IMPORTED)
                for (episode in 3..4) change(episode) { it.copy(isMonitored = true) }
                // The client still has it.
                start(3, 4).shouldBeInstanceOf<StartResult.Refused>()
                downloads().map { it.id } shouldContainExactly listOf(first)

                tracking.states.move(first, tracking.row(first).state, AcquisitionState.FINISHED).shouldNotBeNull()
                base.clock.advance(1.hours)
                start(1).reasons() shouldContain RefusalReason.ALREADY_DOWNLOADED
                change(4) { it.copy(fileState = WantedFileState.GONE) }
                start(3, 4).shouldBeInstanceOf<StartResult.Refused>()
                change(4) { it.copy(fileState = WantedFileState.NONE) }
                itemsOf(started(3, 4)) shouldContainExactlyInAnyOrder listOf(id(3), id(4))
            }
        }

        test("an episode that isn't allowed anymore after the pack was loaded is left out") {
            with(create()) {
                site.load = {
                    base.gate.obstacles[id(2)] = StartObstacle.SUGGESTS_ONLY
                    magnet(it.infoHash!!)
                }
                val download = started(1, 2, 3, 4)
                itemsOf(download) shouldContainExactlyInAnyOrder listOf(id(1), id(3), id(4))
                val search = base.searchDao.find(tracking.row(download).searchId.shouldNotBeNull()).shouldNotBeNull()
                search.itemIds shouldContainExactlyInAnyOrder listOf(id(1), id(3), id(4))
            }
        }

        test("a pack isn't worth it anymore when most episodes aren't allowed") {
            with(create()) {
                site.load = {
                    for (episode in 2..4) base.gate.obstacles[id(episode)] = StartObstacle.NOT_MONITORED
                    magnet(it.infoHash!!)
                }
                start(1, 2, 3, 4).reasons() shouldContain RefusalReason.TOO_MANY_EPISODES
                base.gate.obstacles[id(1)] = StartObstacle.NOT_MONITORED
                start(1, 2, 3, 4).shouldBeInstanceOf<StartResult.Obstacle>().obstacle shouldBe StartObstacle.NOT_MONITORED
                downloads().shouldBeEmpty()
            }
        }

        test("a stored search stays for the episodes that weren't downloaded") {
            with(create()) {
                store()
                for (episode in 3..4) base.gate.obstacles[id(episode)] = StartObstacle.SUGGESTS_ONLY
                start(1, 2, storedSearchId = STORED).shouldBeInstanceOf<StartResult.Started>()
                (1..4).map { item(it).storedSearchId } shouldContainExactly listOf(null, null, STORED, STORED)
                base.searchDao
                    .find(STORED)
                    ?.itemIds
                    .orEmpty() shouldContainExactlyInAnyOrder listOf(id(3), id(4))
                base.searchDao.findResults(STORED).size shouldBe 1
            }
        }

        test("a stored search comes back for all episodes when the download can't be added") {
            with(create()) {
                store()
                db.execute("CREATE TRIGGER refuse BEFORE INSERT ON acquisition BEGIN SELECT RAISE(ABORT, 'refused'); END")
                shouldThrowAny { start(1, 2, storedSearchId = STORED) }
                downloads().shouldBeEmpty()
                for (episode in 1..4) {
                    val search = base.searchDao.find(item(episode).storedSearchId.shouldNotBeNull()).shouldNotBeNull()
                    search.itemIds shouldContain id(episode)
                    base.searchDao.findResults(search.id).size shouldBe 1
                }
            }
        }

        test("a crash before the download is added starts nothing") {
            with(create()) {
                store()
                val used = createReleaseSearch(ReleaseSearchId("used"), version)
                    .copy(itemIds = listOf(id(1), id(2)), chosenBy = ChosenBy.SERVER)
                base.searchDao.save(used, listOf(createReleaseSearchResult(used.id, 1)), replaced = STORED)
                base.restart()
                base.next.run()
                downloads().shouldBeEmpty()
                (1..4).map { item(it).storedSearchId } shouldContainExactly listOf(null, null, STORED, STORED)
            }
        }

        test("a show of the same name needs a year or an id") {
            with(create()) {
                site.has(match(nameOf("S01E01"), 1))
                db.execute("UPDATE wanted_title SET namesake = 'FOUND'")
                start(1).reasons() shouldContain RefusalReason.UNCERTAIN_TITLE
                db.execute("UPDATE wanted_title SET namesake = 'ACCEPTED'")
                started(1)
            }
        }

        context("after a pack that failed") {
            test("the next one brings what is still needed") {
                with(create()) {
                    val first = started(1, 2, 3, 4)
                    change(4) { it.copy(fileState = WantedFileState.GONE) }
                    db.execute("DELETE FROM metadata WHERE id = ?", id(3).value)
                    tracking.titles.computeIfPresent(MetadataId("show")) { _, title -> title.without(id(3)) }
                    base.fail(first)
                    base.next.run()
                    val second = base.findNext(first).shouldNotBeNull()
                    second.infoHash shouldBe hash(2)
                    itemsOf(second.id) shouldContainExactlyInAnyOrder listOf(id(1), id(2))
                }
            }

            test("an episode that isn't allowed anymore doesn't hold back the others") {
                with(create()) {
                    val first = started(1, 2, 3, 4)
                    base.gate.obstacles[id(1)] = StartObstacle.SUGGESTS_ONLY
                    base.fail(first)
                    base.next.run()
                    itemsOf(base.findNext(first).shouldNotBeNull().id) shouldContainExactlyInAnyOrder listOf(id(2), id(3), id(4))
                }
            }

            test("the episodes are searched one by one when there is no other") {
                with(create()) {
                    site.has(pack(1))
                    change(3) { it.copy(nextSearchAt = base.clock.now() + 5.days) }
                    val first = started(1, 2, 3, 4)
                    change(4) { it.copy(fileState = WantedFileState.GONE, nextSearchAt = null) }
                    val soon = base.clock.now() + 1.hours
                    base.fail(first)
                    base.next.run()
                    base.findNext(first).shouldBeNull()
                    (1..4).map { item(it).nextSearchAt } shouldContainExactly listOf(soon, soon, soon, null)
                    base.searchDao.find(tracking.row(first).searchId ?: STORED).shouldBeNull()
                }
            }

            test("a release that somebody has asked for plans no searches when it fails") {
                with(create()) {
                    site.has(pack(1))
                    val first = start(1, 2, 3, 4, chosenBy = ChosenBy.SEARCH_NOW).shouldBeInstanceOf<StartResult.Started>().id
                    base.fail(first, AcquisitionReason.CLIENT_ERROR)
                    base.next.run()
                    base.findNext(first).shouldBeNull()
                    (1..4).map { item(it).nextSearchAt }.toSet() shouldBe setOf(null)
                }
            }
        }
    })
