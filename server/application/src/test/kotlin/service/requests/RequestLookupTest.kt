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
package anystream.service.requests

import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.DeletedTitles
import anystream.commands.WorkerOutcome
import anystream.data.MetadataDbQueries
import anystream.db.CreateRequestResult
import anystream.db.LibraryDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.WantedTitleDao
import anystream.db.bindTestDatabase
import anystream.db.createMediaRequest
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.api.MediaRequest
import anystream.models.api.MovieResponse
import anystream.models.api.TvShowResponse
import anystream.routes.RequestException
import anystream.service.acquisition.TitleLookup
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val DUNE = "wire:movie:1"
private const val BEAR = "wire:tv:2"
private val START = Instant.parse("2026-12-28T12:00:00Z")

private fun rated(
    index: Int,
    rating: String?,
) = ProviderRecord.Movie(
    remoteId = RemoteId("wire:movie:$index"),
    title = "Movie $index",
    releaseDate = Instant.parse("2024-02-27T00:00:00Z"),
    certification = rating,
    certificationCountry = "US",
    images = listOf(ProviderImageSource("https://image.test/$index.jpg", ImageType.POSTER)),
)

/** @param dates of the episodes by season. */
private fun show(
    rating: String?,
    vararg dates: Pair<Int, List<Instant?>>,
): ProviderRecord.TvShow {
    val id = RemoteId(BEAR)
    return ProviderRecord.TvShow(
        remoteId = id,
        title = "The Bear",
        firstAirDate = Instant.parse("2022-06-23T00:00:00Z"),
        certification = rating,
        certificationCountry = "US",
        seasons = dates.map { (season, episodes) ->
            ProviderRecord.TvSeason(
                remoteId = RemoteId("$BEAR-$season"),
                showRemoteId = id,
                seasonNumber = season,
                episodes = episodes.mapIndexed { index, date ->
                    ProviderRecord.TvEpisode(RemoteId("$BEAR-$season-${index + 1}"), id, season, index + 1, "Episode", airDate = date)
                },
            )
        },
    )
}

private fun ProviderRecord.toMatch(): ProviderMatch =
    when (this) {
        is ProviderRecord.Movie -> ProviderMatch(ProviderId("wire"), remoteId, MediaKind.MOVIE, title, 2024, images = images)
        is ProviderRecord.TvShow -> ProviderMatch(ProviderId("wire"), remoteId, MediaKind.TV, title, 2022, images = images)
        else -> error("Not a title")
    }

class RequestLookupTest :
    FunSpec({
        val db by bindTestDatabase()

        class Fixture {
            var now = START
            private val clock = object : Clock {
                override fun now() = this@Fixture.now
            }
            val library = TestLibrary(db)
            val metadata = MetadataDao(db)
            val requests = MediaRequestDao(db)
            var hasClient = true
            var hasSite = true

            /** What the provider has. */
            val records = ConcurrentHashMap<String, ProviderRecord>()
            val found = CopyOnWriteArrayList<ProviderRecord>()
            val failures = ConcurrentHashMap.newKeySet<String>()
            val loaded = CopyOnWriteArrayList<String>()
            val searched = CopyOnWriteArrayList<ProviderQuery>()
            private val running = AtomicInteger()
            val mostAtOnce = AtomicInteger()

            private val unreachable = WorkerOutcome.Failure.ProviderFailure("wire", IOException("Not reachable"))
            private val provider = mockk<CoreMetadataService> {
                coEvery { search(any()) } answers {
                    val query = firstArg<ProviderQuery>()
                    searched += query
                    if (query.mediaKind.name in failures) {
                        unreachable
                    } else {
                        WorkerOutcome.Success(found.filter { it.remoteId.kind == query.mediaKind }.map { it.toMatch() })
                    }
                }
                coEvery { fetch(any()) } coAnswers {
                    val id = firstArg<RemoteId>().canonical
                    loaded += id
                    val count = running.incrementAndGet()
                    mostAtOnce.updateAndGet { maxOf(it, count) }
                    delay(5.milliseconds)
                    running.decrementAndGet()
                    val record = records[id]
                    when {
                        id in failures -> unreachable
                        record == null -> WorkerOutcome.Failure.ProviderFailure("wire", notFound())
                        else -> WorkerOutcome.Success(record)
                    }
                }
            }
            private val queries = mockk<MetadataDbQueries> {
                coEvery { findMediaById(any(), any(), any(), any(), any()) } answers {
                    // Pages for requests never have files.
                    check(!thirdArg<Boolean>())
                    MovieResponse(mockk(relaxed = true) { every { title } returns "Stored" })
                }
            }
            val deleted = mutableSetOf<MetadataId>()
            private val statuses = mockk<RequestStatuses> {
                coEvery { find(any(), any()) } answers {
                    firstArg<List<MediaRequestRow>>().map {
                        MediaRequest(
                            it.id!!,
                            it.remoteId,
                            mediaKind = it.mediaKind,
                            title = it.title,
                            season = it.season,
                            createdAt = it.createdAt,
                        )
                    }
                }
            }
            val deletedTitles = mockk<DeletedTitles> {
                coEvery { find(any()) } answers
                    { firstArg<Collection<MetadataId>>().filter { it in deleted }.toSet() }
            }
            val lookup = RequestLookup(
                titles = TitleLookup(provider, metadata, queries, clock),
                metadataDao = metadata,
                wantedDao = WantedTitleDao(db),
                requestDao = requests,
                libraryDao = LibraryDao(db),
                clients = mockk { coEvery { findEnabled() } answers { if (hasClient) listOf(mockk()) else emptyList() } },
                sites = mockk { coEvery { findEnabled(any()) } answers { if (hasSite) listOf(mockk()) else emptyList() } },
                settings = SettingsDao(db),
                statuses = statuses,
                deletedTitles = deletedTitles,
                clock = clock,
            )
            lateinit var anna: Requester

            suspend fun start(access: ContentAccess = ContentAccess.All) {
                library.libraryId(MediaKind.MOVIE)
                library.libraryId(MediaKind.TV)
                anna = Requester(library.addUser("anna"), access)
            }

            fun add(vararg titles: ProviderRecord) {
                titles.forEach { records[it.remoteId.canonical] = it }
                found += titles
            }

            suspend fun search(
                query: String = "dune",
                requester: Requester = anna,
                canApprove: Boolean = false,
            ) = lookup.search(query, requester, canApprove)

            suspend fun findOptions(
                id: String,
                requester: Requester = anna,
                canApprove: Boolean = false,
            ) = lookup.findOptions(id, requester, canApprove)

            fun limited(
                maxAge: Int,
                allowsUnrated: Boolean = false,
            ) = Requester(anna.userId, ContentAccess(maxAge = maxAge, allowsUnrated = allowsUnrated))

            /** Gives a title of the server the id of the provider. */
            fun connect(
                id: MetadataId,
                remoteId: String,
            ) = db.execute("UPDATE metadata SET remote_id = ? WHERE id = ?", remoteId, id.value)

            suspend fun request(
                remoteId: String,
                change: (MediaRequestRow) -> MediaRequestRow = { it },
            ): MediaRequestRow {
                val row = createMediaRequest(anna.userId!!, remoteId).copy(mediaKind = RemoteId(remoteId).kind)
                return (requests.create(change(row), dailyLimit = null) as CreateRequestResult.Created).request
            }
        }

        test("movies and shows are found in turns, with what the server has") {
            Fixture().run {
                start()
                add(*(1..30).map { rated(it + 100, "R") }.toTypedArray(), show("TV-MA", 1 to listOf(START)))
                val present = library.addMovie("present")
                connect(present, "wire:movie:102")
                val request = request("wire:movie:103")
                val results = search()
                results.size shouldBe 21
                results.take(3).map { it.remoteId } shouldBe listOf("wire:movie:101", BEAR, "wire:movie:102")
                results.first().run {
                    title shouldBe "Movie 101"
                    year shouldBe 2024
                    posterUrl shouldBe "https://image.test/101.jpg"
                    metadataId.shouldBeNull()
                    hasFiles shouldBe false
                    this.request.shouldBeNull()
                }
                results.single { it.metadataId == present }.hasFiles shouldBe true
                results.filter { it.request != null }.map { it.remoteId to it.request?.id } shouldBe listOf("wire:movie:103" to request.id)
                // Without a limit the ratings don't matter.
                loaded.shouldBeEmpty()
            }
        }

        test("nothing can be found or requested without a client, a site or a library") {
            Fixture().run {
                start()
                add(rated(1, "G"), show("TV-G", 1 to listOf(START)))
                findOptions(DUNE)?.canRequest shouldBe true
                hasClient = false
                search().shouldBeEmpty()
                findOptions(DUNE)?.canRequest shouldBe false
                hasClient = true
                hasSite = false
                search().shouldBeEmpty()
                findOptions(DUNE)?.canRequest shouldBe false
                hasSite = true
                searched.shouldBeEmpty()

                val movies = Requester(anna.userId, ContentAccess(setOf(library.libraryId(MediaKind.MOVIE))))
                search(requester = movies).map { it.remoteId } shouldBe listOf(DUNE)
                searched.map { it.mediaKind } shouldBe listOf(MediaKind.MOVIE)
                findOptions(DUNE, movies)?.canRequest shouldBe true
                findOptions(BEAR, movies)?.canRequest shouldBe false
            }
        }

        test("with an age limit only what is certainly allowed is found") {
            Fixture().run {
                start()
                add(rated(1, "G"), rated(2, "R"), rated(3, null), rated(4, "PG"), rated(5, "G"), rated(6, "G"), rated(7, "PG"))
                add(show("TV-MA", 1 to listOf(START)))
                failures += "wire:movie:5"
                // An administrator has rated it differently, in a library or not.
                db.execute("UPDATE metadata SET min_age = 18 WHERE id = ?", library.addMovie("strict", minAge = 0).value)
                connect(MetadataId("strict"), "wire:movie:6")
                val child = limited(maxAge = 12)
                search(requester = child).map { it.remoteId } shouldBe listOf("wire:movie:1", "wire:movie:4", "wire:movie:7")
                search(requester = limited(maxAge = 12, allowsUnrated = true)).map { it.remoteId } shouldBe
                    listOf("wire:movie:1", "wire:movie:3", "wire:movie:4", "wire:movie:7")
                (mostAtOnce.get() in 2..4) shouldBe true
                // Only the one that didn't work is asked for again.
                loaded.groupingBy { it }.eachCount().filterValues { it > 1 } shouldBe mapOf("wire:movie:5" to 2)
            }
        }

        test("with an age limit only the first results of each kind are looked at") {
            Fixture().run {
                start()
                add(*(1..15).map { rated(it, "G") }.toTypedArray())
                search(requester = limited(maxAge = 6)).size shouldBe 10
                loaded.size shouldBe 10
            }
        }

        test("a title above the age limit is the same as one that doesn't exist") {
            Fixture().run {
                start()
                add(rated(1, "R"), rated(2, null), rated(3, "G"), show("TV-MA", 1 to listOf(START)))
                val hidden = library.addMovie("hidden", minAge = 18)
                connect(hidden, "wire:movie:3")
                // Wire reads both as the same number.
                records["wire:movie:003"] = records.getValue("wire:movie:3")
                val child = limited(maxAge = 12)
                listOf(DUNE, BEAR, "wire:movie:2", "wire:movie:3", "wire:movie:003", "hidden", "wire:movie:99", "other", "a:b:c", "$BEAR-1")
                    .forEach { id ->
                        withClue(id) {
                            lookup.findPage(id, child, canApprove = false).shouldBeNull()
                            findOptions(id, child).shouldBeNull()
                            lookup.findTitle(id, child).shouldBeNull()
                        }
                    }
                // The provider was asked about each of them, and none was faster the next time.
                loaded.sorted() shouldBe listOf(DUNE, "wire:movie:003", "wire:movie:2", "wire:movie:3", "wire:movie:99", BEAR).sorted()
                failures += "wire:movie:3"
                failures += "wire:movie:98"
                now += 2.hours
                listOf("wire:movie:3", "wire:movie:98").forEach { id ->
                    shouldThrow<RequestException> { lookup.findPage(id, child, canApprove = false) }.problem shouldBe
                        RequestProblem.PROVIDER_UNREACHABLE
                }
                (lookup.findPage(DUNE, anna, canApprove = false) as MovieResponse).movie.title shouldBe "Movie 1"
                lookup.findPage("wire:movie:2", limited(12, allowsUnrated = true), canApprove = false).shouldNotBeNull()
            }
        }

        test("a title in a hidden library looks like any other that isn't here") {
            Fixture().run {
                start()
                add(rated(1, "PG"), rated(2, "PG"), show("TV-G", 1 to listOf(START - 9.days, START - 2.days)))
                val movie = library.addMovie("hidden", minAge = 10)
                connect(movie, DUNE)
                val series = library.addShow("hidden-show", mapOf(1 to 2, 2 to 2), minAge = 0)
                connect(series, BEAR)
                val others = library.addDirectory(MediaKind.MOVIE).libraryId
                val otherShows = library.addDirectory(MediaKind.TV).libraryId
                val ben = Requester(library.addUser("ben"), ContentAccess(setOf(others, otherShows)))
                // Somebody else has asked for it.
                request(DUNE)

                val results = search(requester = ben)
                results.forEach { result ->
                    result.metadataId.shouldBeNull()
                    result.hasFiles shouldBe false
                    result.request.shouldBeNull()
                }
                findOptions(DUNE, ben) shouldBe findOptions("wire:movie:2", ben)
                findOptions(BEAR, ben)!!.run {
                    latestSeason?.number shouldBe 1
                    latestSeason?.isHere shouldBe false
                    allEpisodes?.isHere shouldBe false
                }
                (lookup.findPage(DUNE, ben, canApprove = false) as MovieResponse).movie.title shouldBe "Movie 1"
                lookup.findPage("hidden", ben, canApprove = false).shouldBeNull()
                // Whoever creates a request has to know it.
                lookup.findTitle(DUNE, ben)?.metadataId shouldBe movie
                lookup.findTitle(BEAR, ben)!!.run {
                    metadataId shouldBe series
                    episodes.map { it.season } shouldBe listOf(1, 1)
                    episodeOrder shouldBe ""
                }
                (lookup.findPage(DUNE, anna, canApprove = false) as MovieResponse).movie.title shouldBe "Stored"
                // Those who can see it get it by each spelling of its id.
                records["wire:movie:01"] = records.getValue(DUNE)
                lookup.findTitle("wire:movie:01", anna)?.remoteId shouldBe DUNE
                (lookup.findPage("wire:movie:01", anna, canApprove = false) as MovieResponse).movie.title shouldBe "Stored"
            }
        }

        test("nobody learns that others have asked for a title") {
            Fixture().run {
                start()
                add(rated(1, "PG"), rated(2, "PG"))
                val movie = library.addMovie("wanted", hasFile = false)
                connect(movie, DUNE)
                WantedTitleDao(db).add(createWantedTitle(movie), createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)))
                val ben = Requester(library.addUser("ben"), ContentAccess.All)
                request(DUNE)

                suspend fun find(
                    requester: Requester,
                    canApprove: Boolean = false,
                ) = search(requester = requester, canApprove = canApprove).find { it.remoteId == DUNE }?.metadataId
                find(ben).shouldBeNull()
                find(ben, canApprove = true) shouldBe movie
                find(anna) shouldBe movie
                (lookup.findPage(DUNE, ben, canApprove = false) as MovieResponse).movie.title shouldBe "Movie 1"
                (lookup.findPage(DUNE, anna, canApprove = false) as MovieResponse).movie.title shouldBe "Stored"
                lookup.findPage("wanted", ben, canApprove = false).shouldBeNull()
                findOptions(DUNE, ben) shouldBe findOptions("wire:movie:2", ben)
                library.addFile(movie)
                find(ben) shouldBe movie
            }
        }

        test("only those who manage downloads learn what comes back that was deleted") {
            Fixture().run {
                start()
                add(rated(1, "PG"), show("TV-G", 1 to listOf(START - 9.days, START - 2.days)))
                val movie = library.addMovie("movie", hasFile = false)
                connect(movie, DUNE)
                val series = library.addShow("show", mapOf(1 to 2, 2 to 2), hasFile = { _, _ -> false }, airedAt = START - 9.days)
                connect(series, BEAR)
                deleted += listOf(movie, MetadataId("show-s1e1"), MetadataId("show-s2e2"))
                findOptions(DUNE)?.deletedCount shouldBe 0
                findOptions(DUNE, canApprove = true)?.deletedCount shouldBe 1
                findOptions(BEAR, canApprove = true)!!.run {
                    deletedCount shouldBe 2
                    latestSeason?.deletedCount shouldBe 1
                    allEpisodes?.deletedCount shouldBe 2
                }
            }
        }

        test("searches are kept, and each user can only start some") {
            Fixture().run {
                start()
                add(rated(1, "G"))
                repeat(3) { search("  Dune   Part ") }
                search("dune part")
                searched.size shouldBe 2
                searched.first().text shouldBe "Dune Part"
                repeat(29) { search("other $it") }
                shouldThrow<RequestException> { search("one more") }.problem shouldBe RequestProblem.TOO_MANY
                search("dune part").size shouldBe 1
                search("one more", Requester(library.addUser("ben"), ContentAccess.All)).size shouldBe 1
                // It's kept for everybody.
                search("one more").size shouldBe 1
                shouldThrow<RequestException> { search("and one more") }
                search("and one more", canApprove = true).size shouldBe 1
                now += 1.minutes
                search("next minute").size shouldBe 1
                val count = searched.size
                now += 10.minutes
                search("dune part").size shouldBe 1
                searched.size shouldBe count + 2
            }
        }

        test("a provider that doesn't answer is an error, unless it answers for the other kind") {
            Fixture().run {
                start()
                add(rated(1, "G"), show("TV-G", 1 to listOf(START)))
                failures += MediaKind.MOVIE.name
                search().map { it.remoteId } shouldBe listOf(BEAR)
                failures += MediaKind.TV.name
                shouldThrow<RequestException> { search("other") }.problem shouldBe RequestProblem.PROVIDER_UNREACHABLE
                failures.clear()
                // The error wasn't kept.
                search().size shouldBe 2
            }
        }

        test("a new show offers the season that is running and all others") {
            Fixture().run {
                start()
                val old = START - 500.days
                val running = listOf(START - 7.days, START, START + 7.days, null)
                add(show("TV-MA", 0 to listOf(old), 1 to listOf(old, old), 2 to running, 3 to listOf(START + 300.days)))
                val options = findOptions(BEAR)!!
                options.canRequest shouldBe true
                options.needsApproval shouldBe true
                options.latestSeason!!.run {
                    number shouldBe 2
                    episodeCount shouldBe 4
                    upcomingCount shouldBe 2
                    isHere shouldBe false
                }
                options.allEpisodes!!.run {
                    seasonCount shouldBe 3
                    episodeCount shouldBe 7
                    isHere shouldBe false
                }
                (
                    lookup.findPage(
                        BEAR,
                        anna,
                        canApprove = false,
                    ) as TvShowResponse
                ).seasons.map { it.seasonNumber to it.episodeCount } shouldBe
                    listOf(0 to 1, 1 to 2, 2 to 4, 3 to 1)

                lookup.findOptions(BEAR, anna, canApprove = true)?.needsApproval shouldBe false
                db.execute(
                    "INSERT INTO setting (key, value, type, tier, category, title, description, default_value, updated_at) " +
                        "VALUES ('requests.mode', 'automatic', 'string', 'basic', 'downloads', '', '', 'approve', 0)",
                )
                findOptions(BEAR)?.needsApproval shouldBe false
                lookup.findTitle(BEAR, anna)!!.run {
                    title shouldBe "The Bear"
                    year shouldBe 2022
                    minAge shouldBe 17
                    metadataId.shouldBeNull()
                    episodes.size shouldBe 7
                }
            }
        }

        test("a show with nothing but specials can't be requested") {
            Fixture().run {
                start()
                add(show("TV-G", 0 to listOf(START)))
                findOptions(BEAR)!!.run {
                    canRequest shouldBe false
                    latestSeason.shouldBeNull()
                    allEpisodes.shouldBeNull()
                }
            }
        }

        test("a show of the server tells what is here") {
            Fixture().run {
                start()
                val series = library.addShow("show", mapOf(0 to 1, 1 to 2, 2 to 2), { season, _ -> season == 2 }, START - 9.days)
                findOptions(series.value)!!.run {
                    // Nobody knows what it's called at the provider.
                    canRequest shouldBe false
                    request.shouldBeNull()
                }
                lookup.findTitle(series.value, anna).shouldBeNull()
                connect(series, BEAR)
                db.execute("INSERT INTO show_order (metadata_id, applied_order) VALUES ('show', 'dvd')")
                listOf(series.value, BEAR).forEach { id ->
                    findOptions(id)!!.run {
                        canRequest shouldBe true
                        latestSeason?.number shouldBe 2
                        latestSeason?.isHere shouldBe true
                        allEpisodes?.seasonCount shouldBe 2
                        allEpisodes?.episodeCount shouldBe 4
                        allEpisodes?.isHere shouldBe false
                    }
                }
                // The details that only the provider has can be missing.
                failures += BEAR
                lookup.findTitle(series.value, anna)!!.run {
                    remoteId shouldBe BEAR
                    metadataId shouldBe series
                    posterUrl.shouldBeNull()
                    episodes.map { it.season } shouldBe listOf(1, 1, 2, 2)
                    episodeOrder shouldBe "dvd"
                }
                findOptions("show-s1").shouldBeNull()
                db.execute("DELETE FROM media_link WHERE metadata_id = 'show-s2e2'")
                findOptions(series.value)?.latestSeason?.isHere shouldBe false
            }
        }

        test("the options have the own requests that go on, and the last one") {
            Fixture().run {
                start()
                add(rated(1, "G"), show("TV-G", 1 to listOf(START - 500.days), 2 to listOf(START - 1.days)))
                findOptions(DUNE)?.request.shouldBeNull()
                val movie = request(DUNE)
                findOptions(DUNE)?.request?.id shouldBe movie.id

                val old = request(BEAR) { it.copy(season = 1) }
                findOptions(BEAR)!!.run {
                    request?.id shouldBe old.id
                    latestSeason?.request.shouldBeNull()
                    allEpisodes?.request.shouldBeNull()
                }
                val all = request(BEAR)
                findOptions(BEAR)!!.run {
                    // The season is a part of it.
                    latestSeason?.request?.id shouldBe all.id
                    allEpisodes?.request?.id shouldBe all.id
                }
                requests.end(listOf(all.id!!), RequestState.DENIED, titleId = null, decidedBy = null, now, "No")
                findOptions(BEAR)!!.run {
                    // It can be requested again.
                    request?.id shouldBe all.id
                    latestSeason?.request.shouldBeNull()
                    allEpisodes?.request.shouldBeNull()
                }
                val again = request(BEAR) { it.copy(season = 2) }
                findOptions(BEAR)!!.run {
                    latestSeason?.request?.id shouldBe again.id
                    allEpisodes?.request.shouldBeNull()
                }
                requests.end(listOf(again.id!!), RequestState.WITHDRAWN, titleId = null, decidedBy = null, now, null)
                findOptions(BEAR)?.request?.id shouldBe all.id
            }
        }
    })

private fun notFound(): ResponseException = mockk(relaxed = true) { every { response.status } returns HttpStatusCode.NotFound }
