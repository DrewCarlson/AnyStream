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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.item
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.importing.ImportEpisode
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProtocol
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.release.EpisodeNumbers
import anystream.acquisition.release.NumberedEpisode
import anystream.acquisition.release.NumberedOrder
import anystream.acquisition.tracking.MOVIE
import anystream.acquisition.tracking.targetOf
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.QualityProfileDao
import anystream.db.ReleaseBlocking
import anystream.db.TEST_PROFILE
import anystream.db.TitleSearchDao
import anystream.db.WantedTitleDao
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.replaceReleaseDates
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.ReleaseDateType
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseProviderId
import anystream.models.RequestPurpose
import anystream.models.SearchCategory
import anystream.models.TitleReleaseDateRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import anystream.models.api.SearchedProviderState
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val EPISODE = "Dark.Harbor.S01E02.1080p.WEB-DL.x264-GROUP"

private fun ReleaseSearchState.stateOf(site: FakeSite) = providers.single { it.id.value == site.id }

private val SearchedRelease.title: String get() = locations.first().match.title
private val SearchedRelease.reasons: List<RefusalReason?> get() = refusals.map { it.reason }

class ReleaseSearchTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun setUp(): SearchFixture = SearchFixture(db).setUp()

        val movie = ReleaseSearchRequest(targetOf("movie"))

        test("the id comes first, and names only when it finds nothing good") {
            setUp().run {
                addMovie(imdbId = "tt1234567")
                val byId = sites.add(FakeSite("id") { findsImdbIds = true }).has(match(MOVIE, 1))
                val without = sites.add(FakeSite("without") { findsImdbIds = true })
                without.answer = { query ->
                    listOf(if (query.imdbId == null) match(MOVIE, 2) else match("Quiet.River.2024.CAM", 3))
                }
                val result = searchAll(movie)

                byId.queries.single().run {
                    imdbId shouldBe "tt1234567"
                    text.shouldBeNull()
                    category shouldBe ReleaseCategory.MOVIES
                }
                without.texts shouldContainExactly listOf(null, "quiet river 2024")
                result.isRunning.shouldBeFalse()
                result.releases
                    .take(2)
                    .all { it.isAccepted }
                    .shouldBeTrue()
                result.releases
                    .last()
                    .isAccepted
                    .shouldBeFalse()
                result.stateOf(without).run {
                    state shouldBe SearchedProviderState.DONE
                    resultCount shouldBe 2
                }
            }
        }

        test("a policy goes on with names as long as something is missing that it waits for") {
            setUp().run {
                val profiles = QualityProfileDao(db)
                val profile = profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile()
                val codec = item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.WAIT)
                profiles.save(profile.withPolicy(ReleasePolicy(listOf(codec)), savedAt = null).toRow())
                addMovie(imdbId = "tt1234567")
                val some = sites.add(FakeSite("some") { findsImdbIds = true })
                some.answer = { query -> listOf(match(MOVIE, if (query.imdbId == null) 2 else 1)) }
                val all = sites.add(FakeSite("all") { findsImdbIds = true })
                all.answer = { listOf(match("Quiet.River.2024.1080p.WEB-DL.x265-GROUP", 3)) }
                searchAll(movie)
                some.texts shouldContainExactly listOf(null, "quiet river 2024")
                all.texts shouldContainExactly listOf(null)
            }
        }

        test("other names are searched without accents, and at most three of them") {
            setUp().run {
                addMovie()
                addNames("movie", "Río Tranquilo", "Tihi, Reka!", "Quiet River", "Der stille Fluss", "Le fleuve calme et long")
                val site = sites.add(FakeSite("site"))
                searchAll(movie)
                site.texts shouldContainExactly listOf("quiet river 2024", "tihi reka 2024", "rio tranquilo 2024", "der stille fluss 2024")

                site.queries.clear()
                searchAll(ReleaseSearchRequest(targetOf("movie"), usesOtherNames = false))
                site.texts shouldContainExactly listOf("quiet river 2024")

                // Releases with one of them are the same movie.
                site.has(match("Rio.Tranquilo.2024.1080p.WEB-DL.x264-GROUP", 1))
                searchAll(movie)
                    .releases
                    .single()
                    .reasons
                    .shouldBeEmpty()
            }
        }

        test("a slow site doesn't hold up the others, and what it had found counts") {
            setUp().run {
                addMovie(imdbId = "tt1234567")
                val slow = sites.add(FakeSite("slow") { findsImdbIds = true })
                slow.answer = { query -> if (query.text == null) listOf(match("Quiet.River.2024.720p.CAM", 1)) else awaitCancellation() }
                val fast = sites.add(FakeSite("fast")).has(match(MOVIE, 2))
                runTest {
                    val states = search.search(movie).toList()
                    states.last().run {
                        isRunning.shouldBeFalse()
                        stateOf(slow).run {
                            state shouldBe SearchedProviderState.FAILED
                            problem shouldBe ProviderProblem.TOO_SLOW
                            resultCount shouldBe 1
                        }
                        releases.map { it.title } shouldContainExactly listOf(MOVIE, "Quiet.River.2024.720p.CAM")
                    }
                    states
                        .first { it.stateOf(fast).state == SearchedProviderState.DONE }
                        .stateOf(slow)
                        .state shouldBe SearchedProviderState.RUNNING
                }
            }
        }

        test("two accounts at the same site have more time, as they wait for each other") {
            setUp().run {
                addMovie()
                val accounts = listOf("first", "second", "alone").map { name ->
                    sites.add(FakeSite(name), host = if (name == "alone") name else "shared").apply {
                        answer = {
                            delay(45.seconds)
                            emptyList()
                        }
                    }
                }
                runTest {
                    val result = search.search(ReleaseSearchRequest(targetOf("movie"), usesOtherNames = false)).last()
                    accounts.map { result.stateOf(it).problem } shouldContainExactly listOf(null, null, ProviderProblem.TOO_SLOW)
                }
            }
        }

        test("a broken site only stops its own search") {
            setUp().run {
                addMovie()
                val limited = sites.add(FakeSite("limited"))
                limited.answer = { throw siteError(ReleaseProviderProblem.LIMIT_REACHED) }
                val broken = sites.add(FakeSite("broken"))
                broken.answer = { error("The address had a $SECRET") }
                val timeout = sites.add(FakeSite("timeout"))
                // One of its own, which looks like the one of the search.
                timeout.answer = { withTimeout(1.milliseconds) { awaitCancellation() } }
                sites.add(FakeSite("good")).has(match(MOVIE, 1))
                val result = searchAll(movie)
                result.stateOf(limited).problem shouldBe ProviderProblem.LIMIT_REACHED
                result.stateOf(broken).problem shouldBe ProviderProblem.UNEXPECTED_ANSWER
                result.stateOf(timeout).problem shouldBe ProviderProblem.UNEXPECTED_ANSWER
                result.providers.count { it.state == SearchedProviderState.FAILED } shouldBe 3
                result.releases
                    .single()
                    .isAccepted
                    .shouldBeTrue()
            }
        }

        test("sites know whether a person waits for it") {
            setUp().run {
                addMovie()
                searchAll(movie)
                searchAll(ReleaseSearchRequest(targetOf("movie"), purpose = RequestPurpose.PLANNED))
                sites.purposes shouldContainExactly listOf(RequestPurpose.PERSON, RequestPurpose.PLANNED)
            }
        }

        test("sites that are paused, unsuited or not chosen aren't asked") {
            setUp().run {
                addMovie()
                val until = clock.now() + 1.hours
                val paused = sites.add(FakeSite("paused"), problem = ProviderProblem.BLOCKED, pausedUntil = until)
                val anime = sites.add(FakeSite("shows") { categories = setOf(ReleaseCategory.SHOWS) })
                val result = searchAll(movie)
                result.stateOf(paused).run {
                    state shouldBe SearchedProviderState.SKIPPED
                    problem shouldBe ProviderProblem.BLOCKED
                    pausedUntil shouldBe until
                }
                result.stateOf(anime).run {
                    state shouldBe SearchedProviderState.SKIPPED
                    problem.shouldBeNull()
                }
                val chosen = sites.add(FakeSite("chosen"))
                searchAll(ReleaseSearchRequest(targetOf("movie"), providerIds = setOf(ReleaseProviderId("chosen"))))
                    .providers
                    .map { it.id.value } shouldBe listOf("chosen")
                chosen.queries.size shouldBe 1
                (paused.queries + anime.queries).shouldBeEmpty()
            }
        }

        test("a site that only has anime is asked for shows and movies that are anime, and for no others") {
            setUp().run {
                addMovie()
                addShow()
                val site = sites.add(FakeSite("anime") { categories = setOf(ReleaseCategory.ANIME) })
                sites.add(FakeSite("adult") { categories = setOf(ReleaseCategory.ADULT) }).answer = { error("It isn't asked") }
                val requests = listOf(movie, ReleaseSearchRequest(targetOf("show-s1e2")))
                val ids = listOf("movie", "show")
                ids.forEach { addNames(it, language = "en") }
                requests.forEach { searchAll(it) }
                site.queries.shouldBeEmpty()
                ids.forEach { addNames(it, language = "ja") }
                requests.forEach { request ->
                    searchAll(request).providers.single { it.id.value == "adult" }.state shouldBe SearchedProviderState.SKIPPED
                    site.queries.isEmpty().shouldBeFalse()
                    site.queries.all { it.category == ReleaseCategory.ANIME }.shouldBeTrue()
                    site.queries.clear()
                }
            }
        }

        test("a site that only has anime isn't asked for a title that a person says isn't any") {
            setUp().run {
                addMovie()
                val site = sites.add(FakeSite("anime") { categories = setOf(ReleaseCategory.ANIME) })
                for (language in listOf(null, "ja")) {
                    withClue(language) {
                        addNames("movie", language = language)
                        TitleSearchDao(db).chooseAnime(MetadataId("movie"), null)
                        searchAll(movie)
                        site.queries.isEmpty().shouldBeFalse()
                        site.queries.clear()
                        TitleSearchDao(db).chooseAnime(MetadataId("movie"), false)
                        searchAll(movie)
                        site.queries.shouldBeEmpty()
                    }
                }
            }
        }

        test("a site without a filter is only asked once for shows and movies that are anime") {
            setUp().run {
                addMovie()
                addShow()
                listOf("movie", "show").forEach { addNames(it, language = "ja") }
                val all = setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS, ReleaseCategory.ANIME)
                val open = sites.add(
                    FakeSite("open") {
                        categories = all
                        unfilteredCategories = all
                    },
                )
                val sorted = sites.add(
                    FakeSite("sorted") {
                        categories = all
                        unfilteredCategories = setOf(ReleaseCategory.ANIME)
                    },
                )
                searchAll(movie)
                open.queries.single().run {
                    text shouldBe "quiet river 2024"
                    category shouldBe ReleaseCategory.MOVIES
                    otherCategories shouldBe setOf(ReleaseCategory.ANIME)
                }
                sorted.queries.map { it.category to it.otherCategories } shouldContainExactly
                    listOf(ReleaseCategory.MOVIES to emptySet(), ReleaseCategory.ANIME to emptySet())

                open.queries.clear()
                searchAll(ReleaseSearchRequest(targetOf("show-s1e2")))
                open.texts shouldContain "dark harbor S01E02"
                open.texts.distinct() shouldBe open.texts
            }
        }

        test("the same torrent of several sites is one release") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("many"), priority = 30).has(match(MOVIE, 10) { seeders = 500 })
                sites.add(FakeSite("few")).has(match(MOVIE, 10) { seeders = 5 })
                sites.add(FakeSite("some")).has(match(MOVIE, 10) { seeders = 50 }.apply { infoHash = infoHash?.uppercase() })
                sites.add(FakeSite("other")).has(match(MOVIE, 11), match("$MOVIE-2", id = "no-hash"))
                val result = searchAll(movie)
                result.releases.size shouldBe 3
                result.releases.first { it.key == hash(10) }.run {
                    locations.map { it.providerId.value } shouldContainExactly listOf("some", "few", "many")
                    decision?.candidate?.seeders shouldBe 500
                }
                result.releases.map { it.key } shouldContain "other-no-hash"
            }
        }

        test("a text without a title") {
            setUp().run {
                addMovie()
                val all = sites.add(FakeSite("all")).has(
                    match("Few.Seeders", 1) { seeders = 2 },
                    match("Many.Seeders", 2) { seeders = 200 },
                    match("Setup.v1.2.exe", 3),
                )
                val single = sites.add(FakeSite("single") { hasAllCategories = false })
                sites.add(FakeSite("usenet", ReleaseProtocol.USENET)).has(match("Some.Post") { seeders = null })
                val result = searchAll(ReleaseSearchRequest(text = "  some words "))
                all.queries.single().run {
                    text shouldBe "some words"
                    category.shouldBeNull()
                }
                single.queries.map { it.category } shouldContainExactly listOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS)
                result.releases.map { it.title } shouldContainExactly
                    listOf("Many.Seeders", "Setup.v1.2.exe", "Few.Seeders", "Some.Post")
                result.releases.all { it.decision == null }.shouldBeTrue()
                // Programs are fine for somebody who looks for one.
                result.releases.flatMap { release -> release.reasons.map { release.title to it } } shouldBe
                    listOf("Some.Post" to RefusalReason.NO_CLIENT)

                searchAll(ReleaseSearchRequest(text = "words", category = SearchCategory.SHOWS))
                all.queries.last().category shouldBe ReleaseCategory.SHOWS
            }
        }

        test("results of a text are compared with the title") {
            setUp().run {
                addMovie(imdbId = "tt1234567")
                val site = sites.add(FakeSite("site") { findsImdbIds = true }).has(
                    match("Other.River.2024.1080p.WEB-DL.x264-GROUP", 1),
                    match("Quiet.River.2024.1080p.WEB-DL.mkv.exe", 2),
                    match(MOVIE, 3),
                )
                val result = searchAll(ReleaseSearchRequest(targetOf("movie"), text = "River"))
                site.texts shouldContainExactly listOf("River")
                result.releases.first().run {
                    title shouldBe MOVIE
                    reasons.shouldBeEmpty()
                }
                result.releases
                    .associate {
                        it.locations
                            .first()
                            .match.infoHash to it.reasons
                    }.run {
                        getValue(hash(1)) shouldContain RefusalReason.OTHER_TITLE
                        getValue(hash(2)) shouldContain RefusalReason.DANGEROUS_FILE
                    }
            }
        }

        test("blocked releases") {
            setUp().run {
                addMovie()
                tracking.addMovie("other")
                val blocked = listOf(
                    Triple("movie", hash(1), AcquisitionReason.STALLED),
                    Triple("other", hash(2), AcquisitionReason.STALLED),
                    Triple("other", hash(3), AcquisitionReason.DANGEROUS_FILE),
                )
                blocked.forEachIndexed { index, (title, hash, reason) ->
                    val row = createAcquisition("download$index", MetadataId(title), infoHash = hash)
                    tracking.states.add(row, listOf(MetadataId(title)))
                    val isForAll = reason == AcquisitionReason.DANGEROUS_FILE
                    val blocking = ReleaseBlocking(expiresAt = null, isForAllTitles = isForAll)
                    tracking.states.move(row.id, AcquisitionState.SENDING, AcquisitionState.FAILED, reason, blocking = blocking)
                }
                sites.add(FakeSite("site")).has(match("$MOVIE-1", 1), match("$MOVIE-2", 2), match("$MOVIE-3", 3))

                fun ReleaseSearchState.reasons() = releases.associate { it.key to it.reasons }

                searchAll(movie).reasons() shouldBe mapOf(
                    hash(1) to listOf(RefusalReason.BLOCKED),
                    hash(2) to emptyList<RefusalReason>(),
                    hash(3) to listOf(RefusalReason.DANGEROUS_FILE),
                )
                // Without a title, only what is dangerous for everybody counts.
                searchAll(ReleaseSearchRequest(text = "river")).reasons() shouldBe mapOf(
                    hash(1) to emptyList<RefusalReason>(),
                    hash(2) to emptyList<RefusalReason>(),
                    hash(3) to listOf(RefusalReason.DANGEROUS_FILE),
                )
            }
        }

        test("another title with the same name") {
            setUp().run {
                addMovie()
                tracking.addMovie("remake")
                addNames("remake", "Quiet River")
                sites.add(FakeSite("site")).has(match("Quiet.River.1080p.WEB-DL.x264-GROUP", 1), match(MOVIE, 2))
                searchAll(movie).releases.associate { it.title to it.reasons } shouldBe mapOf(
                    "Quiet.River.1080p.WEB-DL.x264-GROUP" to listOf(RefusalReason.UNCERTAIN_TITLE),
                    MOVIE to emptyList<RefusalReason>(),
                )
            }
        }

        test("releases for what is loading or in the library already") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("site")).has(match(MOVIE, 1))
                val version = createWantedVersion(MetadataId("movie"), tracking.library.libraryId(MediaKind.MOVIE))
                WantedTitleDao(db).add(createWantedTitle(MetadataId("movie")), version)
                val download = createAcquisition("download", MetadataId("movie"), version.libraryId, AcquisitionState.DOWNLOADING)
                    .copy(versionId = version.id, tier = 0, points = 0)
                tracking.states.add(download, listOf(MetadataId("movie")))

                suspend fun reasons() = searchAll(movie).releases.single().reasons
                reasons() shouldContainExactly listOf(RefusalReason.ALREADY_DOWNLOADING)

                // It has no sources anymore, so another one is needed.
                tracking.dao.update(download.id) { it.copy(isSuperseded = true) }
                reasons().shouldBeEmpty()

                tracking.library.addFile(MetadataId("movie"))
                searchAll(movie).releases.single().run {
                    reasons shouldContain RefusalReason.FILE_NOT_BOUND
                    replacesFiles.shouldBeTrue()
                }
            }
        }

        test("an episode") {
            setUp().run {
                addShow(imdbId = "tt7654321")
                val numbers = sites.add(
                    FakeSite("numbers") {
                        findsImdbIds = true
                        findsEpisodeNumbers = true
                    },
                )
                val pages = sites.add(
                    FakeSite("pages") {
                        findsImdbIds = true
                        hasPages = true
                        hasTextSearch = false
                    },
                )
                pages.answer = { query -> if (query.page == 1) listOf(match(EPISODE, 1)) else emptyList() }
                pages.hasMore = { it.page == 1 }
                val text = sites.add(FakeSite("text"))
                val result = searchAll(ReleaseSearchRequest(targetOf("show-s1e2")))
                numbers.queries.map { listOf(it.text, it.imdbId, it.season, it.episode) } shouldContainExactly listOf(
                    listOf(null, "tt7654321", 1, 2),
                    listOf("dark harbor", null, 1, 2),
                )
                pages.queries.map { it.page to it.season } shouldContainExactly listOf(1 to null, 2 to null)
                text.texts shouldContainExactly listOf("dark harbor S01E02")
                result.releases.single().run {
                    reasons.shouldBeEmpty()
                    broughtItems shouldBe setOf(MetadataId("show-s1e2"))
                }
            }
        }

        test("seasons, single episodes of them and shows") {
            setUp().run {
                addShow(episodes = 5)
                val site = sites.add(FakeSite("site"))
                searchAll(ReleaseSearchRequest(targetOf("show-s1")))
                site.texts shouldContainExactly listOf("dark harbor S01")
                site.queries.clear()
                searchAll(ReleaseSearchRequest(targetOf("show", "show-s1e2", "show-s1e4")))
                site.texts shouldContainExactly listOf("dark harbor S01", "dark harbor S01E02", "dark harbor S01E04")
            }
        }

        test("an episode with other numbers") {
            setUp().run {
                tracking.library.libraryId(MediaKind.TV)
                val id = MetadataId("show")
                tracking.library.addShow("show", mapOf(1 to 2, 2 to 2), hasFile = { _, _ -> false })
                val ids = listOf("show-s1e1", "show-s1e2", "show-s2e1", "show-s2e2").map(::MetadataId)
                val day = LocalDate(2026, 12, 20)
                val usual = ids.mapIndexed { index, episode -> NumberedEpisode(episode, index / 2 + 1, index % 2 + 1) }
                val aired = ids.mapIndexed { index, episode -> NumberedEpisode(episode, 1, index + 1) }
                tracking.titles[id] = ImportTitle(
                    id = id,
                    kind = MediaKind.TV,
                    title = "Dark Harbor",
                    runtime = 40.minutes,
                    episodes = usual.map { ImportEpisode(it.id, it.season, it.number, airDate = day) },
                    numbers = EpisodeNumbers(listOf(NumberedOrder("default", usual), NumberedOrder("aired", aired))),
                )
                val site = sites.add(FakeSite("site") { categories += ReleaseCategory.ANIME })
                val request = ReleaseSearchRequest(targetOf("show-s2e1"))
                addNames("show", language = "en")
                searchAll(request)
                site.texts shouldContainExactly listOf("dark harbor S02E01", "dark harbor S01E03")
                site.queries.clear()

                // Where anime is a category of its own, releases have the number through all seasons.
                addNames("show", language = "ja")
                searchAll(request)
                site.queries.filter { it.category == ReleaseCategory.SHOWS }.map { it.text } shouldContainExactly
                    listOf("dark harbor S02E01", "dark harbor S01E03")
                site.queries.filter { it.category == ReleaseCategory.ANIME }.map { it.text } shouldContainExactly
                    listOf("dark harbor 03", "dark harbor S02E01", "dark harbor S01E03")
                site.queries.clear()

                addNames("show", language = "en")
                val version = createWantedVersion(id, tracking.library.libraryId(MediaKind.TV))
                WantedTitleDao(db).add(createWantedTitle(id).copy(numbering = ReleaseNumbering.DAILY), version)
                searchAll(request)
                site.texts shouldContainExactly listOf("dark harbor 2026 12 20")
            }
        }

        test("the title is gone") {
            setUp().run {
                sites.add(FakeSite("site"))
                shouldThrow<AcquisitionException> { searchAll(movie) }.problem shouldBe AcquisitionProblem.TITLE_NOT_FOUND
            }
        }

        test("ids of the sites tell movies apart that have the same name") {
            setUp().run {
                addMovie(imdbId = "tt1234567")
                sites.add(FakeSite("site")).has(
                    match(MOVIE, 1) { imdbId = "tt0087182" },
                    // Some leave out the zeros or the letters.
                    match("$MOVIE-2", 2) { imdbId = "1234567" },
                )
                val releases = searchAll(movie).releases.associateBy { it.key }
                releases.getValue(hash(1)).reasons shouldContain RefusalReason.OTHER_TITLE
                releases.getValue(hash(2)).isAccepted.shouldBeTrue()
            }
        }

        test("a movie can have come out a year earlier or later somewhere else") {
            setUp().run {
                addMovie()
                val results = listOf(2022, 2023, 2025, 2026).map { match("Quiet.River.$it.1080p.WEB-DL.x264-GROUP", it) }
                sites.add(FakeSite("site")).has(*results.toTypedArray())
                val accepted = searchAll(movie).releases.filter { it.isAccepted }.map { it.key }
                accepted shouldContainExactlyInAnyOrder listOf(hash(2023), hash(2025))

                // There is another movie of that year.
                tracking.addMovie("remake", title = "Quiet River", year = 2025)
                addNames("movie", "Quiet River")
                addNames("remake", "Quiet River")
                db.execute("UPDATE metadata SET first_available_at = '2025-06-01T00:00:00Z' WHERE id = 'remake'")
                searchAll(movie).releases.filter { it.isAccepted }.map { it.key } shouldNotContain hash(2025)
            }
        }

        test("a movie is searched with every year in which it has appeared") {
            setUp().run {
                addMovie()
                val dates = listOf("2024-12-20", "2025-02-01", "2025-06-01", "2031-01-01").map {
                    TitleReleaseDateRow(MetadataId("movie"), ReleaseDateType.CINEMA, it, LocalDate.parse(it))
                }
                db.replaceReleaseDates(MetadataId("movie"), dates)
                val site = sites.add(FakeSite("site"))
                searchAll(movie)
                site.texts shouldContainExactly listOf("quiet river 2024", "quiet river 2025")
            }
        }

        test("a show of another country with the same name") {
            setUp().run {
                addShow()
                val bare = match("Dark.Harbor.S01E02.1080p.WEB-DL.x264-GROUP", 1)
                val american = match("Dark.Harbor.US.S01E02.1080p.WEB-DL.x264-GROUP", 2)
                val request = ReleaseSearchRequest(targetOf("show-s1e2"))
                val site = sites.add(FakeSite("site")).has(bare)
                searchAll(request)
                    .releases
                    .single()
                    .reasons
                    .shouldBeEmpty()

                // Nobody knows which of the two it is.
                site.has(bare, american)
                searchAll(request).releases.forEach { it.reasons shouldContainExactly listOf(RefusalReason.UNCERTAIN_TITLE) }

                // One of the names of the show says it.
                addNames("show", "Dark Harbor", "Dark Harbor (US)")
                searchAll(request).releases.associate { it.key to it.reasons } shouldBe
                    mapOf(hash(1) to listOf(RefusalReason.UNCERTAIN_TITLE), hash(2) to emptyList())
            }
        }

        test("a program isn't hidden by another name of the same torrent") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("first"), priority = 1).has(match(MOVIE, 1))
                sites.add(FakeSite("second"), priority = 2).has(match("$MOVIE.mkv.exe", 1))
                searchAll(movie).releases.single().run {
                    isAccepted.shouldBeFalse()
                    finalRefusals.size shouldBe 1
                }
            }
        }

        test("a site can't fill the memory") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("site")).has(*(1..2_000).map { match("Some.Result.$it", it) }.toTypedArray())
                sites.add(FakeSite("other")).has(match(MOVIE, 5_000))
                val releases = searchAll(movie).releases
                releases.size shouldBe 501
                releases.first().isAccepted.shouldBeTrue()
            }
        }
    })
