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
package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.PlaybackHistoryDao
import anystream.db.ShowOrder
import anystream.db.ShowOrderDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.isEpisodeChosen
import anystream.db.pojos.toMediaLink
import anystream.library.CommandCoordinator
import anystream.library.EpisodeOrderEditor
import anystream.library.ShowMatcher
import anystream.library.jobs.JobPayload
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrderEpisode
import anystream.metadata.core.api.ProviderOrders
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.ProblemCode
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.models.api.ChooseEpisodeOrderBody
import anystream.models.api.DEFAULT_EPISODE_ORDER
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrdersResponse
import anystream.models.api.ProblemGroupResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val SHOW_ID = RemoteId.parseOrThrow("wire:tv:1")

/** A show with the seasons of each order, as lists of the default numbers of their episodes. "1-1+1-2" are two with one number. */
private class ShowProvider : MetadataProvider {
    override val id = ProviderId("wire")
    override val mediaKinds = setOf(MediaKind.TV)
    var default = seasonsOf((1..12).map { "1-$it" })
    val orders = linkedMapOf<String, Pair<EpisodeOrderKind, List<List<String>>>>()

    /** What the provider says instead of the orders. */
    var ordersOutcome: WorkerOutcome<ProviderOrders?>? = null
    var orderRequests = 0

    /** By the default numbers. */
    val titles = mutableMapOf<String, String>()

    fun seasonsOf(vararg seasons: List<String>): List<List<String>> = seasons.toList()

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        if (query.relatedTo != null) return WorkerOutcome.Success(emptyList())
        return WorkerOutcome.Success(listOf(ProviderMatch(id, SHOW_ID, MediaKind.TV, "Show")))
    }

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = WorkerOutcome.Success(arrange(default, order = null))

    override suspend fun fetchInOrder(
        showId: RemoteId,
        order: String,
        isCurrent: Boolean,
    ): WorkerOutcome<ProviderRecord> = orders[order]?.let { WorkerOutcome.Success(arrange(withOthers(it.second), order)) } ?: fetch(showId)

    override suspend fun findOrders(showId: RemoteId): WorkerOutcome<ProviderOrders?> {
        orderRequests++
        return ordersOutcome ?: WorkerOutcome.Success(
            ProviderOrders(
                default = toOrder(DEFAULT_EPISODE_ORDER, EpisodeOrderKind.DEFAULT, default),
                others = orders.map { (id, order) -> toOrder(id, order.first, order.second) },
            ),
        )
    }

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = WorkerOutcome.Failure.IoFailure()

    /** The show has all episodes that the order leaves out in a season behind the last one. */
    private fun withOthers(seasons: List<List<String>>): List<List<String>> {
        val arranged = seasons.map { season -> season.map { it.substringBefore('+') } }
        val others = default.flatten() - arranged.flatten().toSet()
        return if (others.isEmpty()) arranged else arranged + listOf(others)
    }

    private fun toOrder(
        id: String,
        kind: EpisodeOrderKind,
        seasons: List<List<String>>,
    ) = ProviderOrder(
        id = id,
        name = id,
        kind = kind,
        source = "tvdb",
        seasonCount = seasons.size,
        episodeCount = seasons.sumOf { it.size },
        episodes = seasons.flatMapIndexed { season, episodes ->
            episodes.flatMapIndexed { index, numbers ->
                numbers.split('+').map { ProviderOrderEpisode(season + 1, index + 1, RemoteId.parseOrThrow("wire:tv:1-$it")) }
            }
        },
    )

    private fun arrange(
        seasons: List<List<String>>,
        order: String?,
    ) = ProviderRecord.TvShow(
        remoteId = SHOW_ID,
        title = "Show",
        seasons = seasons.mapIndexed { season, episodes ->
            ProviderRecord.TvSeason(
                remoteId = RemoteId.parseOrThrow("wire:tv:1-${season + 1}"),
                showRemoteId = SHOW_ID,
                seasonNumber = season + 1,
                episodes = episodes.mapIndexed { index, number ->
                    ProviderRecord.TvEpisode(
                        remoteId = RemoteId.parseOrThrow("wire:tv:1-$number"),
                        showRemoteId = SHOW_ID,
                        seasonNumber = season + 1,
                        episodeNumber = index + 1,
                        title = titles[number].orEmpty(),
                    )
                },
            )
        },
        order = order,
    )
}

/** Processes the files of a show whose default order isn't the one of the files. */
class ShowOrderMatchingTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val orderDao by bindForTest({ ShowOrderDao(db) })
        val fs by bindFileSystem()
        val provider by bindForTest({ ShowProvider() })
        val jobDao by bindForTest({ SqliteJobDao(db) })
        val queue by bindForTest({ SqliteJobQueue(jobDao) })
        val core by bindForTest({
            CoreMetadataService(ProviderChain(setOf(provider)), MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
        })
        val coordinator by bindForTest({
            CommandCoordinator(jobDao, PolicyResolver(jobDao, SqliteCommandPolicyDao(db)), stubJobScopeResolver())
        })
        val editor by bindForTest({ EpisodeOrderEditor(core, orderDao, mediaLinkDao, libraryDao, jobDao, coordinator) })

        fun makeIdentifier() =
            Identifier(
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                metadataDao = metadataDao,
                showOrderDao = orderDao,
                queue = queue,
                coordinator = coordinator,
                core = core,
                fs = fs,
                lifecycle = LifecyclePublisher(),
                scanner = MediaFileScanner(mediaLinkDao, libraryDao, metadataDao, fs, testMediaChangeNotifier()),
                music = mockk(),
                audiobooks = mockk(),
                books = mockk(),
            )
        val identifier by bindForTest({ makeIdentifier() })
        val refresher by bindForTest({
            MetadataRefresher(
                coreMetadataService = core,
                imageStore = mockk(relaxed = true),
                metadataDao = metadataDao,
                mediaLinkDao = mediaLinkDao,
                queue = queue,
                lifecycle = LifecyclePublisher(),
                nfoExporter = mockk(relaxed = true),
                bookDetails = mockk(relaxed = true),
                musicDetails = mockk(relaxed = true),
                logos = mockk(relaxed = true),
            )
        })

        beforeTest { libraryDao.insertDefaultLibraries() }

        suspend fun directoryId(path: Path): DirectoryId =
            libraryDao.fetchDirectoryByPath(path.toString())?.id
                ?: libraryDao
                    .insertDirectory(
                        parentId = if (path.nameCount == 1) null else directoryId(path.parent),
                        libraryId = libraryDao
                            .fetchLibraries()
                            .first { it.mediaKind == MediaKind.TV && (it.name == "Editions") == path.startsWith("/editions") }
                            .id,
                        path = path.toString(),
                    ).id

        /** Runs all jobs until nothing is left. Those that wait for the provider stay where they are. */
        suspend fun process(worker: Identifier = identifier) {
            while (true) {
                val job = queue.claimNext(Stage.REFRESH_METADATA, "test") ?: queue.claimNext(Stage.IDENTIFY, "test") ?: return
                when (val outcome = if (job.row.stage == Stage.IDENTIFY) worker.run(job) else refresher.run(job)) {
                    is WorkerOutcome.Success -> {
                        jobDao.complete(job.row.id, 1, outcome.value)
                    }

                    is WorkerOutcome.Failure -> {
                        val isTerminal = outcome !is WorkerOutcome.Failure.NotReady
                        jobDao.fail(job.row.id, "", 1, terminal = isTerminal, problem = outcome.toProblem(job.row.stage))
                    }
                }
            }
        }

        suspend fun submit(id: MediaLinkId) {
            queue.submit(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, id.value, "/x/${id.value}", nextAttemptAt = 0))
        }

        suspend fun add(
            names: List<String>,
            folder: String = "Show",
            root: String = "/tv",
        ) = names.forEach { name ->
            val file = fs.getPath("$root/$folder/$name.mkv")
            file.parent.createDirectories()
            val link = file.createFile().toMediaLink(MediaKind.TV, Descriptor.VIDEO, directoryId(file.parent))
            mediaLinkDao.insertLink(link)
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED)
            submit(link.id)
        }

        fun season(
            number: Int,
            episodes: IntRange,
        ) = episodes.map { "S0${number}E${it.toString().padStart(2, '0')}" }

        suspend fun show(): Metadata = metadataDao.findByRemoteId(SHOW_ID.canonical).shouldNotBeNull()

        /** The default numbers of the episodes that the files have, by their names. */
        suspend fun matches(
            folder: String = "Show",
            root: String = "/tv",
        ): Map<String, String?> =
            mediaLinkDao.findByBasePath("$root/$folder").associate { link ->
                val episode = link.metadataId?.let { metadataDao.find(it) }
                fs
                    .getPath(link.filePath!!)
                    .fileName
                    .toString()
                    .removeSuffix(".mkv") to episode?.remoteId?.removePrefix("wire:tv:1-")
            }

        /** Where the show has its episodes, by their default numbers. */
        suspend fun shown(): Map<String, String> =
            metadataDao.findAllByRootIdAndType(show().id, MediaType.TV_EPISODE).filter { it.remoteId != null }.associate {
                it.remoteId!!.removePrefix("wire:tv:1-") to "${it.parentIndex}x${it.index}"
            }

        /** Like after a switch of the order. */
        suspend fun matchAgain() =
            mediaLinkDao.findFilesToRenumber(show().id).forEach { link ->
                queue.submit(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = link.id.value,
                        targetPath = "/x/${link.id.value}",
                        nextAttemptAt = 0,
                        payload = JobPayload.Renumber.encode(),
                    ),
                )
            }

        suspend fun uncertain() = mediaLinkDao.findIdsWithProblem("/tv/Show", ProblemCode.UNCERTAIN_MATCH)

        suspend fun findOrders(): EpisodeOrdersResponse =
            editor.find(show()).shouldBeInstanceOf<WorkerOutcome.Success<EpisodeOrdersResponse>>().value

        val halves = listOf((1..6).map { "1-$it" }, (7..12).map { "1-$it" })
        val reversed = listOf((1..6).map { "1-$it" }, (12 downTo 7).map { "1-$it" })
        val bySeasons = (season(1, 1..6) + season(2, 1..6)).zip(halves.flatten()).toMap()

        test("a show gets the only order that has all seasons of its files") {
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves
            provider.orders["absolute"] = EpisodeOrderKind.ABSOLUTE to provider.default
            add(bySeasons.keys.toList())
            process()
            matches() shouldBe bySeasons
            uncertain().shouldBeEmpty()
            shown().values.toSet() shouldBe (1..2).flatMap { season -> (1..6).map { "${season}x$it" } }.toSet()
            orderDao.find(show().id) shouldBe ShowOrder(display = "aired", applied = "aired", files = "aired")
            provider.orderRequests shouldBe 1

            // The next season of the files follows the same order.
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves + listOf(listOf("2-1"))
            provider.default += listOf(listOf("2-1"))
            add(listOf("S03E01"))
            process()
            matches()["S03E01"] shouldBe "2-1"
            shown()["2-1"] shouldBe "3x1"
        }

        test("files that were matched before the others showed the order are corrected") {
            provider.default = listOf((1..8).map { "1-$it" }, (1..4).map { "2-$it" })
            val aired = listOf((1..4).map { "1-$it" }, (5..8).map { "1-$it" }, (1..4).map { "2-$it" })
            provider.orders["aired"] = EpisodeOrderKind.AIRED to aired
            add(season(1, 1..4) + season(2, 1..4))
            process()
            // Nothing tells that it isn't the default order.
            matches()["S02E01"] shouldBe "2-1"
            provider.orderRequests shouldBe 0

            add(season(3, 1..4))
            process(makeIdentifier())
            matches() shouldBe ((1..3).flatMap { season(it, 1..4) }).zip(aired.flatten()).toMap()
        }

        test("nothing changes when several orders have all numbers") {
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves
            provider.orders["dvd"] = EpisodeOrderKind.DVD to reversed
            add(bySeasons.keys.toList())
            process()
            matches() shouldBe bySeasons.mapValues { (name, episode) -> episode.takeIf { name.startsWith("S01") } }
            orderDao.find(show().id) shouldBe ShowOrder()
            shown().values.toSet() shouldBe (1..12).map { "1x$it" }.toSet()
        }

        test("nothing changes when an administrator chose the order") {
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves
            add(season(1, 1..6))
            process()
            provider.orderRequests shouldBe 0
            editor.choose(show(), ChooseEpisodeOrderBody(DEFAULT_EPISODE_ORDER), userId = null) shouldBe WorkerOutcome.Success(true)
            add(season(2, 1..6))
            process()
            matches()["S02E01"] shouldBe null
            orderDao.find(show().id) shouldBe ShowOrder(isChosen = true)

            editor.reset(show(), userId = null)
            process(makeIdentifier())
            matches() shouldBe bySeasons
            findOrders().run { listOf(current, fileOrder, isChosen, isUpdating) } shouldBe listOf("aired", "aired", false, false)
        }

        test("an older service without orders keeps what it has") {
            provider.ordersOutcome = WorkerOutcome.Success(null)
            add(bySeasons.keys.toList())
            process()
            matches() shouldContainAll season(1, 1..6).associateWith { bySeasons[it] }
            matches().values.count { it == null } shouldBe 6
            findOrders().options.shouldBeEmpty()
            editor.choose(show(), ChooseEpisodeOrderBody("aired"), userId = null) shouldBe WorkerOutcome.Success(false)
        }

        test("only the files without a certain episode wait until the orders are there") {
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves
            provider.ordersOutcome = WorkerOutcome.Failure.NotReady("wire", System.currentTimeMillis() + 60_000, "")
            add(bySeasons.keys.toList())
            process()
            matches().filterValues { it != null }.keys shouldBe season(1, 1..6).toSet()
            provider.orderRequests shouldBe 1
            val waiting = mediaLinkDao.findIdsWithProblem("/tv/Show", ProblemCode.WAITING_FOR_DETAILS)
            waiting.size shouldBe 6

            provider.ordersOutcome = null
            waiting.forEach { submit(it) }
            process(makeIdentifier())
            matches() shouldBe bySeasons
        }

        test("files with absolute numbers follow an absolute order, while the show keeps its seasons") {
            provider.default = listOf((1..6).map { "1-$it" }, (1..6).map { "2-$it" })
            // It leaves out one of the first season.
            val absolute = listOf(provider.default.flatten() - "1-3")
            provider.orders["absolute"] = EpisodeOrderKind.ABSOLUTE to absolute
            val names = (1..11).map { "Show - ${it.toString().padStart(4, '0')}" }
            add(names)
            process()
            matches() shouldBe names.zip(absolute.single()).toMap()
            uncertain().shouldBeEmpty()
            shown()["2-6"] shouldBe "2x6"
            orderDao.find(show().id) shouldBe ShowOrder()
            provider.orderRequests shouldBe 1
        }

        test("files in one giant season keep the seasons of the show") {
            provider.default = listOf((1..6).map { "1-$it" }, (1..6).map { "2-$it" })
            val all = provider.default.flatten()
            provider.orders["production"] = EpisodeOrderKind.PRODUCTION to listOf(all)
            val names = season(1, 1..12)
            add(names)
            process()
            matches() shouldBe names.zip(all).toMap()
            orderDao.find(show().id) shouldBe ShowOrder(files = "production")
            shown()["2-1"] shouldBe "2x1"
        }

        test("files keep their episodes in a chosen order unless they are in it too") {
            provider.orders["dvd"] = EpisodeOrderKind.DVD to listOf((12 downTo 7).map { "1-$it" }, (1..6).map { "1-$it" })
            val names = season(1, 1..6)
            add(names)
            process()
            val before = names.associateWith { "1-${it.takeLast(1)}" }
            matches() shouldBe before
            val chosen = mediaLinkDao.findByFilePath("/tv/Show/S01E06.mkv").shouldNotBeNull()
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(chosen.id, chosen.metadataId, show().id, isChosen = true))

            editor.choose(show(), ChooseEpisodeOrderBody("unknown"), userId = null) shouldBe WorkerOutcome.Success(false)
            editor.choose(show(), ChooseEpisodeOrderBody("dvd"), userId = null) shouldBe WorkerOutcome.Success(true)
            findOrders().run { listOf(current, isChosen, isUpdating) } shouldBe listOf("dvd", true, true)
            process()
            findOrders().isUpdating shouldBe false
            shown()["1-1"] shouldBe "2x1"
            matches() shouldBe before
            // New files still are in the order of the others.
            add(listOf("S01E07"))
            process()
            matches()["S01E07"] shouldBe "1-7"

            editor.choose(show(), ChooseEpisodeOrderBody("dvd", matchFiles = true), userId = null) shouldBe WorkerOutcome.Success(true)
            process()
            matches().minus("S01E07") shouldBe mapOf(
                "S01E01" to "1-12",
                "S01E02" to "1-11",
                "S01E03" to "1-10",
                "S01E04" to "1-9",
                "S01E05" to "1-8",
                // Somebody chose it.
                "S01E06" to "1-6",
            )
        }

        test("files follow the order of their show after a user chose only the show") {
            provider.orders["dvd"] = EpisodeOrderKind.DVD to listOf((12 downTo 7).map { "1-$it" }, (1..6).map { "1-$it" })
            val names = season(1, 1..3)
            add(names)
            process()
            val matcher = ShowMatcher(mediaLinkDao, libraryDao, jobDao)
            matcher.match(show(), SHOW_ID, userId = null) shouldBe ProblemGroupResult(3)
            findOrders().isUpdating shouldBe true
            process()
            findOrders().isUpdating shouldBe false
            matches() shouldBe names.associateWith { "1-${it.takeLast(1)}" }

            val links = names.map { mediaLinkDao.findByFilePath("/tv/Show/$it.mkv").shouldNotBeNull() }
            links.map { it.isEpisodeChosen } shouldBe listOf(false, false, false)
            val chosen = links.last()
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(chosen.id, chosen.metadataId, show().id, isChosen = true))
            editor.choose(show(), ChooseEpisodeOrderBody("dvd", matchFiles = true), userId = null)
            process()
            matches() shouldBe mapOf("S01E01" to "1-12", "S01E02" to "1-11", "S01E03" to "1-3")
            // The show is still the one that the user chose.
            links.map { mediaLinkDao.findById(it.id)?.chosenAt.shouldNotBeNull() }
        }

        test("numbers behind the last season of an order don't mean the episodes that it leaves out") {
            provider.default = listOf((1..12).map { "1-$it" }, (1..3).map { "2-$it" })
            provider.titles += listOf("2-1" to "The Making of the Show", "2-2" to "Interviews with Everybody")
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves
            add(bySeasons.keys.toList())
            process()
            shown()["2-1"] shouldBe "3x1"

            add(listOf("S03E01", "S03E02 - Something else", "S04E01 - The Making of the Show"))
            process(makeIdentifier())
            matches() shouldBe bySeasons +
                mapOf("S03E01" to null, "S03E02 - Something else" to null, "S04E01 - The Making of the Show" to "2-1")
            uncertain().shouldBeEmpty()
        }

        test("a season that the order doesn't have yet is numbered like the default one, but not for certain") {
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves
            add(bySeasons.keys.toList())
            process()
            provider.default += listOf(emptyList(), listOf("3-1"))
            add(listOf("S03E01"))
            process(makeIdentifier())
            matches()["S03E01"] shouldBe "3-1"
            uncertain().size shouldBe 1

            // It is there by now, but starts with another one.
            provider.default = provider.default.dropLast(1) + listOf(listOf("3-1", "3-2"))
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves + listOf(listOf("3-2", "3-1"))
            core.import(SHOW_ID)
            add(listOf("S03E02"))
            process(makeIdentifier())
            matches().filterKeys { it.startsWith("S03") } shouldBe mapOf("S03E01" to "3-2", "S03E02" to "3-1")
        }

        test("a file has all episodes that share its number, also when the show has the order by now") {
            provider.orders["dvd"] = EpisodeOrderKind.DVD to listOf((1..6).map { "1-$it" }, listOf("1-7+1-8", "1-9", "1-10", "1-11+1-12"))

            suspend fun episodesOf(name: String): List<String> {
                val link = mediaLinkDao.findByFilePath("/tv/Show/$name.mkv").shouldNotBeNull()
                val ids = listOfNotNull(link.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(link.id)
                return ids.map { metadataDao.find(it)!!.remoteId!!.removePrefix("wire:tv:1-") }
            }
            add(season(1, 1..6) + season(2, 1..3))
            process()
            orderDao.find(show().id).applied shouldBe "dvd"
            shown()["1-8"] shouldBe "3x1"
            add(listOf("S02E04"))
            process(makeIdentifier())
            episodesOf("S02E01") shouldBe listOf("1-7", "1-8")
            episodesOf("S02E04") shouldBe listOf("1-11", "1-12")
        }

        test("new files follow the order of the others when the provider doesn't have it anymore") {
            provider.orders["aired"] = EpisodeOrderKind.AIRED to halves
            add(season(1, 1..6) + season(2, 1..4))
            process()
            provider.orders.clear()
            add(listOf("S02E05"))
            process(makeIdentifier())
            matches()["S02E05"] shouldBe "1-11"
            uncertain().shouldBeEmpty()
        }

        test("absolute numbers in the folder of a season stay in it") {
            provider.default = listOf((1..6).map { "1-$it" }, (1..6).map { "2-$it" }, (1..6).map { "3-$it" })
            provider.orders["absolute"] = EpisodeOrderKind.ABSOLUTE to listOf(provider.default.flatten())
            add(listOf("Show - 08"), "Show/Season 2")
            add(listOf("Show - 09"), "Show/Season 3")
            process()
            matches() shouldBe mapOf("Show - 08" to "2-2", "Show - 09" to null)
        }

        test("the files in all folders of a show follow the order that one of them shows") {
            provider.default = listOf((1..8).map { "1-$it" }, (1..4).map { "2-$it" })
            val aired = listOf((1..4).map { "1-$it" }, (5..8).map { "1-$it" }, (1..4).map { "2-$it" })
            provider.orders["aired"] = EpisodeOrderKind.AIRED to aired
            add(season(2, 1..2), folder = "Show (Extended)")
            process()
            matches("Show (Extended)") shouldBe mapOf("S02E01" to "2-1", "S02E02" to "2-2")

            add(season(1, 1..4) + season(2, 1..4) + season(3, 1..4))
            process()
            matches("Show (Extended)") shouldBe mapOf("S02E01" to "1-5", "S02E02" to "1-6")
            orderDao.isRematchDue(show().id) shouldBe false
        }

        val twoSeasons = listOf((1..8).map { "1-$it" }, (1..4).map { "2-$it" })
        val threeSeasons = listOf((1..4).map { "1-$it" }, (5..8).map { "1-$it" }, (1..4).map { "2-$it" })
        val inTwoSeasons = (season(1, 1..8) + season(2, 1..4)).zip(twoSeasons.flatten()).toMap()
        val inThreeSeasons = (1..3).flatMap { season(it, 1..4) }.zip(threeSeasons.flatten()).toMap()

        test("two folders of a show in different orders keep their own, also in two libraries").config(timeout = 60.seconds) {
            libraryDao.insertLibrary(MediaKind.TV, "Editions")
            provider.default = twoSeasons
            provider.orders["aired"] = EpisodeOrderKind.AIRED to threeSeasons
            add(inTwoSeasons.keys.toList(), root = "/editions")
            process()
            matches(root = "/editions") shouldBe inTwoSeasons

            // Nothing tells yet that they are in another order.
            add(season(1, 1..4) + season(2, 1..4))
            process()
            matches()["S02E01"] shouldBe "2-1"
            add(season(3, 1..4))
            process(makeIdentifier())
            matches() shouldBe inThreeSeasons
            matches(root = "/editions") shouldBe inTwoSeasons
            orderDao.find(show().id) shouldBe ShowOrder()
            orderDao.isRematchDue(show().id) shouldBe false

            // Nothing has to be remembered for it.
            matchAgain()
            process(makeIdentifier())
            matches() shouldBe inThreeSeasons
            matches(root = "/editions") shouldBe inTwoSeasons

            // The show follows the files that are left.
            mediaLinkDao.findByBasePath("/editions/Show").forEach { mediaLinkDao.deleteById(it.id) }
            matchAgain()
            process(makeIdentifier())
            matches() shouldBe inThreeSeasons
            orderDao.find(show().id) shouldBe ShowOrder(display = "aired", applied = "aired", files = "aired")
        }

        for (isOtherFirst in listOf(false, true)) {
            val order = if (isOtherFirst) "the other order first" else "the default order first"
            test("two folders in different orders can be found in one scan, $order").config(timeout = 60.seconds) {
                provider.default = twoSeasons
                provider.orders["aired"] = EpisodeOrderKind.AIRED to threeSeasons
                val folders = listOf("Show (Extended)" to inTwoSeasons, "Show" to inThreeSeasons)
                (if (isOtherFirst) folders.reversed() else folders).forEach { (folder, episodes) -> add(episodes.keys.toList(), folder) }
                process()
                matches("Show (Extended)") shouldBe inTwoSeasons
                matches() shouldBe inThreeSeasons
                orderDao.isRematchDue(show().id) shouldBe false
            }
        }

        test("files without an episode get one when their folder turns out to have an order of its own").config(timeout = 60.seconds) {
            provider.default = twoSeasons
            provider.orders["aired"] = EpisodeOrderKind.AIRED to threeSeasons
            add(inTwoSeasons.keys.toList(), folder = "Show (Extended)")
            add(season(1, 1..4) + season(2, 1..4) + season(3, 1..2))
            process()
            matches()["S03E01"] shouldBe null
            add(season(3, 3..4))
            process(makeIdentifier())
            matches() shouldBe inThreeSeasons
            matches("Show (Extended)") shouldBe inTwoSeasons
        }

        test("the order stays although both folders have files with wrong titles").config(timeout = 60.seconds) {
            val firstNames = "Anchor Bridge Candle Desert Engine Forest Garden Harbor Island Jungle Kettle Lantern".split(' ')
            val names = firstNames + listOf("Meadow", "Needle", "Orchard", "Palace", "Quarry", "Ribbon")
            provider.default = listOf((1..12).map { "1-$it" }, (1..6).map { "2-$it" })
            provider.orders["aired"] =
                EpisodeOrderKind.AIRED to listOf((1..6).map { "1-$it" }, (7..12).map { "1-$it" }, (1..6).map { "2-$it" })
            provider.titles += provider.default.flatten().zip(names)
            // Neither order fits all of them.
            val inFiles = listOf("Bridge", "Candle", "Anchor") + names.drop(3)

            fun List<String>.titled() = zip(inFiles) { number, title -> "$number - $title" }
            add((season(1, 1..12) + season(2, 1..6)).titled(), folder = "Show (Extended)")
            process()
            add((1..3).flatMap { season(it, 1..6) }.titled())
            process()
            orderDao.find(show().id) shouldBe ShowOrder()
            matchAgain()
            process(makeIdentifier())
            orderDao.find(show().id) shouldBe ShowOrder()
            orderDao.isRematchDue(show().id) shouldBe false
        }

        test("files get their episodes back when an administrator chose the wrong order") {
            provider.orders["dvd"] = EpisodeOrderKind.DVD to reversed.reversed()
            val names = season(1, 1..6)
            add(names)
            process()
            val before = matches()
            editor.choose(show(), ChooseEpisodeOrderBody("dvd", matchFiles = true), userId = null) shouldBe WorkerOutcome.Success(true)
            process()
            matches()["S01E01"] shouldBe "1-12"

            editor.reset(show(), userId = null)
            findOrders().isUpdating shouldBe true
            // The episodes are moved first.
            val refresh = queue.claimNext(Stage.REFRESH_METADATA, "test").shouldNotBeNull()
            refresher.run(refresh)
            jobDao.complete(refresh.row.id, 1)
            findOrders().isUpdating shouldBe true
            process()
            findOrders().run { listOf(current, isChosen, isUpdating) } shouldBe listOf(DEFAULT_EPISODE_ORDER, false, false)
            matches() shouldBe before
        }

        test("what was watched moves with the files") {
            provider.orders["dvd"] = EpisodeOrderKind.DVD to listOf((2..12).map { "1-$it" } + "1-1")
            val names = season(1, 1..4)
            add(names)
            process()
            val user = TestLibrary(db).addUser("ann")
            val watched = WatchedMediaDao(db)
            val start = Instant.parse("2026-01-01T20:00:00Z")

            suspend fun episodeId(number: Int) = metadataDao.findByRemoteId("wire:tv:1-1-$number")!!.id
            names.take(2).forEachIndexed { index, name ->
                val link = mediaLinkDao.findByFilePath("/tv/Show/$name.mkv").shouldNotBeNull()
                val startedAt = start + index.hours
                val state = PlaybackState(
                    id = PlaybackStateId(name),
                    mediaLinkId = link.id,
                    metadataId = link.metadataId!!,
                    userId = user,
                    position = 20.minutes,
                    runtime = 20.minutes,
                    createdAt = startedAt,
                    updatedAt = startedAt + 20.minutes,
                )
                PlaybackHistoryDao(db).insert(state, startedAt, 20.minutes, isComplete = true)
                watched.markWatched(user, link.metadataId!!, state.updatedAt)
            }
            // Watched somewhere else.
            watched.markWatched(user, episodeId(8), start)
            editor.choose(show(), ChooseEpisodeOrderBody("dvd", matchFiles = true), userId = null)
            process()
            matches() shouldBe names.zip((2..5).map { "1-$it" }).toMap()
            watched.findWatchedAt(user, (1..12).map { episodeId(it) }) shouldBe mapOf(
                episodeId(2) to start + 20.minutes,
                episodeId(3) to start + 80.minutes,
                episodeId(8) to start,
            )
        }
    })
