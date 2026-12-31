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
import anystream.acquisition.FileChoiceException
import anystream.acquisition.decision.SeedingTarget
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.ReleaseFile
import anystream.acquisition.provider.ReleaseProtocol
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.provider.SeveralFilesException
import anystream.acquisition.release.EpisodeNumbers
import anystream.acquisition.release.NumberedEpisode
import anystream.acquisition.release.NumberedOrder
import anystream.acquisition.tracking.MOVIE
import anystream.acquisition.tracking.NZB
import anystream.acquisition.tracking.OTHER_HASH
import anystream.acquisition.tracking.Requester
import anystream.acquisition.tracking.ReversedSecrets
import anystream.acquisition.tracking.magnet
import anystream.acquisition.tracking.targetOf
import anystream.db.MediaLinkReleaseDao
import anystream.db.ReleaseBlocking
import anystream.db.WantedItemDao
import anystream.db.bindTestDatabase
import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.DownloadClientType
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.ReleaseOrigin
import anystream.models.UserId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.SearchReleasesBody
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val PACK = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"

private suspend fun failureOf(request: suspend () -> Unit): AcquisitionException {
    val error = shouldThrow<AcquisitionException> { request() }
    error.stackTraceToString() shouldNotContain SECRET
    return error
}

class ReleaseSearchesTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun setUp(): SearchFixture = SearchFixture(db).setUp()

        val movie = SearchReleasesBody(targetOf("movie"))

        test("results come without the links") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("site")).has(match(MOVIE, 1) { detailsUrl = "https://site.test/1" })
                val found = findAll(movie)
                found.target.shouldNotBeNull().libraryId shouldBe tracking.library.libraryId(MediaKind.MOVIE)
                found.expiresAt shouldBe found.startedAt + 30.minutes
                found.releases.single().run {
                    id shouldBe hash(1)
                    title shouldBe MOVIE
                    quality shouldBe "1080p WEB-DL"
                    items shouldBe listOf(MetadataId("movie"))
                    locations.single().detailsUrl shouldBe "https://site.test/1"
                    isAccepted.shouldBeTrue()
                    canDownload.shouldBeTrue()
                    replacesFiles.shouldBeFalse()
                }
                Json.encodeToString(found) shouldNotContain SECRET
                searches.findProviders().single().categories shouldBe listOf("MOVIES", "SHOWS")
            }
        }

        test("a search belongs to one user and ends") {
            setUp().run {
                addMovie()
                val site = sites.add(FakeSite("site"))
                val user = Requester(UserId("user"), ContentAccess.All)
                val id = searches.start(movie, user).id
                failureOf { searches.find(id, tracking.everybody) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
                failureOf { searches.cancel(id, tracking.everybody) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
                failureOf { searches.download(id, DownloadReleaseBody("1"), tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.SEARCH_NOT_FOUND
                searches.find(id, user).id shouldBe id
                failureOf { searches.download(id, DownloadReleaseBody("unknown"), user) }.problem shouldBe
                    AcquisitionProblem.SEARCH_NOT_FOUND
                clock.advance(30.minutes)
                failureOf { searches.find(id, user) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND

                site.answer = { awaitCancellation() }
                val running = searches.start(movie, user).id
                searches.find(running, user).isRunning.shouldBeTrue()
                searches.cancel(running, user)
                failureOf { searches.find(running, user) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
            }
        }

        test("only the last 20 are kept") {
            setUp().run {
                addMovie()
                val ids = (1..21).map { searches.start(movie, tracking.everybody).id }
                failureOf { searches.find(ids[0], tracking.everybody) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
                ids.drop(1).forEach { searches.find(it, tracking.everybody).id shouldBe it }
            }
        }

        test("users with limits don't see the names of other titles") {
            setUp().run {
                tracking.addMovie(title = "Quiet River", year = 2024, hasFile = true)
                addNames("movie", "Quiet River")
                // This user can't see it, the names of releases mustn't show that it exists.
                tracking.addMovie("remake")
                addNames("remake", "Quiet River")
                sites.add(FakeSite("site")).has(
                    match(MOVIE, 1),
                    match("Hidden.Movie.2020.1080p.WEB-DL.x264-GROUP", 2),
                    match("Quiet.River.1080p.WEB-DL.x264-GROUP", 3),
                    match("Quiet.River.1998.1080p.WEB-DL.x264-GROUP", 4),
                )
                val library = tracking.library.libraryId(MediaKind.MOVIE)
                val limited = Requester(UserId("user"), ContentAccess(libraryIds = setOf(library)))
                failureOf { searches.start(SearchReleasesBody(targetOf("movie"), text = "movie"), limited) }.problem shouldBe
                    AcquisitionProblem.LIBRARY_NOT_ALLOWED
                val id = searches.start(movie, limited).id
                eventually(10.seconds) { searches.find(id, limited).isRunning shouldBe false }
                searches.find(id, limited).releases.map { it.title } shouldBe listOf(MOVIE)
                listOf(hash(2), hash(3), hash(4)).forEach {
                    val hidden = DownloadReleaseBody(it, ignoresRefusals = true)
                    failureOf { searches.download(id, hidden, limited) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
                }
                findAll(movie).releases shouldHaveSize 4
            }
        }

        test("what can't be searched") {
            setUp().run {
                addMovie()
                val limited = Requester(UserId("user"), ContentAccess(libraryIds = emptySet()))
                failureOf { searches.start(SearchReleasesBody(text = "river"), limited) }.problem shouldBe
                    AcquisitionProblem.LIBRARY_NOT_ALLOWED
                failureOf { searches.start(movie, limited) }.problem shouldBe AcquisitionProblem.TITLE_NOT_FOUND
                failureOf { searches.start(SearchReleasesBody(targetOf("other")), tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.TITLE_NOT_FOUND
                shouldThrow<IllegalArgumentException> { searches.start(SearchReleasesBody(text = " "), tracking.everybody) }
            }
        }

        test("an accepted release is downloaded, and the others are stored for later") {
            setUp().run {
                addMovie()
                val target = SeedingTarget(ratio = 2.0)
                sites.add(FakeSite("site"), seedingTarget = target, packSeedingTarget = SeedingTarget(time = 30.days)).has(
                    match(MOVIE, 1) {
                        minimumRatio = 1.0
                        minimumSeedMinutes = 90
                    },
                    match("Quiet.River.2024.720p.WEB-DL.x264-GROUP", 2),
                    match("Quiet.River.2024.CAM.x264-GROUP", 3),
                )
                sites.add(FakeSite("second"), priority = 50).has(match("Quiet.River.2024.720p.WEB-DL.x264-GROUP", 2))
                val row = tracking.row(download(movie, MOVIE))
                row.startedBy shouldBe AcquisitionStart.SEARCH_RESULT
                row.infoHash shouldBe hash(1)
                row.providerName shouldBe "Site site"
                row.tier shouldBe 0
                row.ratioGoal shouldBe 2.0
                row.minimumSeedMinutes shouldBe 90

                val stored = searchDao.find(row.searchId.shouldNotBeNull()).shouldNotBeNull()
                stored.versionId shouldBe row.versionId
                stored.itemIds shouldBe listOf(MetadataId("movie"))
                val results = searchDao.findResults(stored.id)
                results.map { it.providerId.value to it.infoHash } shouldContainExactly listOf("site" to hash(2), "second" to hash(2))
                val second = match("Quiet.River.2024.720p.WEB-DL.x264-GROUP", 2)
                results.first().run {
                    link.shouldBeNull()
                    ReversedSecrets.decrypt(reference.shouldNotBeNull()) shouldBe second.reference
                }
            }
        }

        test("a refused release only on request") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("site")).has(match("Quiet.River.2024.CAM.x264-GROUP", 1), match(MOVIE, 2))
                val found = findAll(movie)
                found.releases.last().run {
                    isAccepted.shouldBeFalse()
                    canDownload.shouldBeTrue()
                }
                failureOf { searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.RELEASE_REFUSED
                val body = DownloadReleaseBody(hash(1), ignoresRefusals = true, seeds = false)
                val row = tracking.row(searches.download(found.id, body, tracking.everybody).id)
                row.startedBy shouldBe AcquisitionStart.USER
                row.seeds shouldBe false
                searchDao.find(row.searchId.shouldNotBeNull())?.seeds shouldBe false
                searchDao.findResults(row.searchId.shouldNotBeNull()).map { it.infoHash } shouldBe listOf(hash(2))
            }
        }

        test("nobody can download something dangerous") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("site")).has(match(MOVIE, 1))
                val first = findAll(movie)
                val unlinked = findAll(SearchReleasesBody(text = "river"))
                val id = searches.download(first.id, DownloadReleaseBody(hash(1)), tracking.everybody).id
                val blocking = ReleaseBlocking(expiresAt = null, isForAllTitles = true)
                tracking.states.move(
                    id,
                    tracking.row(id).state,
                    AcquisitionState.FAILED,
                    AcquisitionReason.DANGEROUS_FILE,
                    blocking = blocking,
                )
                // It was fine at the time of both searches.
                for (search in listOf(first, unlinked)) {
                    val body = DownloadReleaseBody(hash(1), ignoresRefusals = true)
                    failureOf { searches.download(search.id, body, tracking.everybody) }.problem shouldBe AcquisitionProblem.RELEASE_REFUSED
                }
                findAll(movie).releases.single().run {
                    refusals.map { it.reason } shouldContain RefusalReason.DANGEROUS_FILE
                    canDownload.shouldBeFalse()
                }
            }
        }

        test("a result without a title is only downloaded") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("site")).has(match("Some.Program", 1), match(MOVIE, 2))
                val found = findAll(SearchReleasesBody(text = "some"))
                val row = tracking.row(searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody).id)
                row.startedBy shouldBe AcquisitionStart.UNLINKED
                row.metadataId.shouldBeNull()
                row.searchId.shouldBeNull()

                // A person knows what it is after all.
                val linked = searches.download(found.id, DownloadReleaseBody(hash(2), targetOf("movie")), tracking.everybody)
                tracking.row(linked.id).run {
                    startedBy shouldBe AcquisitionStart.SEARCH_RESULT
                    metadataId shouldBe MetadataId("movie")
                }
                val limited = Requester(null, ContentAccess(libraryIds = emptySet()))
                failureOf { searches.download(found.id, DownloadReleaseBody(hash(1)), limited) }.problem shouldBe
                    AcquisitionProblem.LIBRARY_NOT_ALLOWED
            }
        }

        test("another site is used when the first one doesn't have it") {
            setUp().run {
                addMovie()
                val gone = sites.add(FakeSite("gone"), priority = 1).has(match(MOVIE, 1))
                gone.load = { throw siteError(ReleaseProviderProblem.LIMIT_REACHED) }
                val wrong = sites.add(FakeSite("wrong"), priority = 2).has(match(MOVIE, 1))
                wrong.load = { magnet(OTHER_HASH) }
                val last = sites.add(FakeSite("last"), priority = 3).has(match(MOVIE, 1))
                last.load = { error("The address had a $SECRET") }
                val found = findAll(movie)
                failureOf { searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody) }.run {
                    problem shouldBe AcquisitionProblem.RELEASE_NOT_LOADED
                    providerProblem shouldBe ProviderProblem.LIMIT_REACHED
                }
                listOf(gone, wrong, last).map { it.opened.size } shouldBe listOf(1, 1, 1)
                tracking.dao.findEntries(ContentAccess.All).shouldBeEmpty()

                last.load = { magnet(hash(1)) }
                val row = tracking.row(searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody).id)
                row.providerId?.value shouldBe "last"
            }
        }

        test("a site that needs thanks comes last, and a person sees why") {
            setUp().run {
                addMovie()
                val thanks = sites.add(FakeSite("thanks"), priority = 1, needsThanks = true)
                val other = sites.add(FakeSite("other"), priority = 2)
                thanks.has(match(MOVIE, 1), match("Quiet.River.2024.1080p.WEB-DL.x264-OTHER", 2))
                other.has(match(MOVIE, 1))
                val found = findAll(movie)
                found.releases.single { it.id == hash(1) }.run {
                    locations.map { it.providerId.value } shouldBe listOf("other", "thanks")
                    isAccepted.shouldBeTrue()
                }
                found.releases.single { it.id == hash(2) }.run {
                    isAccepted.shouldBeFalse()
                    canDownload.shouldBeTrue()
                    refusals.map { it.reason } shouldBe listOf(RefusalReason.THANKS_NEEDED)
                }
            }
        }

        test("a person chooses one of several files, which only its own account knows") {
            setUp().run {
                addMovie()
                var chosen = emptyList<String?>()

                fun FakeSite.hasFiles() =
                    has(match(MOVIE, 1)).also { site ->
                        site.load = {
                            val fileId = site.chosenFiles.last()
                            chosen = chosen + "$id $fileId"
                            if (fileId == null) {
                                throw SeveralFilesException(listOf(ReleaseFile("7", "$MOVIE.mkv", 5), ReleaseFile("8", "$MOVIE.mp4")))
                            }
                            magnet(hash(1))
                        }
                    }
                sites.add(FakeSite("site"), priority = 1).hasFiles()
                sites.add(FakeSite("second"), priority = 2).hasFiles()
                val found = findAll(movie)
                found.releases
                    .single()
                    .locations
                    .map { it.providerId.value } shouldBe listOf("site", "second")
                val choice = shouldThrow<FileChoiceException> {
                    searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody)
                }.choice
                choice.files.map { listOf(it.id, it.title, it.sizeBytes) } shouldBe
                    listOf(listOf("site:7", "$MOVIE.mkv", 5L), listOf("site:8", "$MOVIE.mp4", null))
                tracking.dao.findEntries(ContentAccess.All).shouldBeEmpty()
                chosen = emptyList()
                searches.download(found.id, DownloadReleaseBody(hash(1), fileId = "site:8"), tracking.everybody)
                chosen shouldBe listOf("site 8")
            }
        }

        test("a download has the name of the file that was loaded, as its release can say less") {
            setUp().run {
                addMovie()
                val page = "https://site.test/details/1"
                val site = sites.add(FakeSite("site")).has(match(MOVIE, 1) { detailsUrl = page })
                site.load = { magnet(hash(1)).also { it.file = ReleaseFile("8", "$MOVIE.PROPER", 5) } }
                val found = findAll(movie)
                val row = tracking.row(searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody).id)
                row.releaseTitle shouldBe "$MOVIE.PROPER"
                row.detailsUrl shouldBe page
                row.infoHash shouldBe hash(1)
            }
        }

        test("nothing stays when the client is missing or it's downloading already") {
            SearchFixture(db).run {
                addMovie()
                val site = sites.add(FakeSite("site")).has(match(MOVIE, 1))
                val before = findAll(movie)
                val unlinked = findAll(SearchReleasesBody(text = "Quiet River"))
                for (found in listOf(before, unlinked)) {
                    val body = DownloadReleaseBody(hash(1), ignoresRefusals = true)
                    shouldThrow<DownloadClientException> { searches.download(found.id, body, tracking.everybody) }.problem shouldBe
                        DownloadClientProblem.NOT_CONFIGURED
                }
                // Loading it can count for a limit of the site.
                site.opened.shouldBeEmpty()
                before.releases.single().run {
                    refusals.single().reason shouldBe RefusalReason.NO_CLIENT
                    canDownload.shouldBeFalse()
                }
                this.setUp()
                searches.download(before.id, DownloadReleaseBody(hash(1)), tracking.everybody)
                val again = DownloadReleaseBody(hash(1), ignoresRefusals = true)
                failureOf { searches.download(before.id, again, tracking.everybody) }.problem shouldBe
                    AcquisitionProblem.ALREADY_DOWNLOADING
                db.fetchCount(RELEASE_SEARCH) shouldBe 1

                val broken = sites.add(FakeSite("site")).has(match("$MOVIE-2", 2))
                broken.load = { DownloadSource.ofMagnetLink("https://$SECRET.test") }
                val invalid = findAll(movie).id
                failureOf { searches.download(invalid, DownloadReleaseBody(hash(2), ignoresRefusals = true), tracking.everybody) }.run {
                    problem shouldBe AcquisitionProblem.RELEASE_NOT_LOADED
                    providerProblem shouldBe ProviderProblem.UNEXPECTED_ANSWER
                }
            }
        }

        test("a season has its own seeding time, and an episode can only be replaced by one that covers it") {
            setUp().run {
                addShow()
                sites.add(FakeSite("site"), seedingTarget = SeedingTarget(1.0), packSeedingTarget = SeedingTarget(time = 2.days)).has(
                    match(PACK, 1),
                    match("Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP", 2),
                    match("Dark.Harbor.S01.720p.WEB-DL.x264-GROUP", 3),
                )
                val season = SearchReleasesBody(targetOf("show-s1"))
                val pack = tracking.row(download(season, PACK))
                pack.seedMinutesGoal shouldBe 2.days.inWholeMinutes.toInt()
                tracking.dao.findItems(pack.id).size shouldBe 3
                searchDao.findResults(pack.searchId.shouldNotBeNull()).map { it.infoHash } shouldBe listOf(hash(3))
                fail(pack.id)

                val episode = tracking.row(download(season, "Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP"))
                episode.ratioGoal shouldBe 1.0
                tracking.dao.findItems(episode.id).map { it.metadataId.value } shouldBe listOf("show-s1e1")
                searchDao.find(episode.searchId.shouldNotBeNull())?.itemIds shouldBe listOf(MetadataId("show-s1e1"))
                searchDao.findResults(episode.searchId.shouldNotBeNull()).map { it.infoHash } shouldBe listOf(hash(3))
            }
        }

        test("a person says which order the numbers have") {
            setUp().run {
                addShow()
                val id = MetadataId("show")
                val ids = (1..3).map { MetadataId("show-s1e$it") }
                val present = tracking.titles.getValue(id)
                val orders = listOf(ids, listOf(ids[1], ids[0], ids[2])).mapIndexed { index, order ->
                    NumberedOrder("order$index", order.mapIndexed { number, episode -> NumberedEpisode(episode, 1, number + 1) })
                }
                tracking.titles[id] = ImportTitle(
                    id = id,
                    kind = MediaKind.TV,
                    title = present.title,
                    runtime = present.runtime,
                    episodes = present.episodes,
                    numbers = EpisodeNumbers(orders),
                )
                sites.add(FakeSite("site")).has(match("Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP", 1))
                val found = findAll(SearchReleasesBody(targetOf("show-s1e2")))
                found.releases.single().run {
                    refusals.map { it.reason } shouldContainExactly listOf(RefusalReason.UNCERTAIN_EPISODE)
                    episodeChoices.map { it.order } shouldContainExactlyInAnyOrder listOf("order0", "order1")
                }
                for (order in listOf(null, "order0", "other")) {
                    failureOf {
                        searches.download(found.id, DownloadReleaseBody(hash(1), episodeOrder = order), tracking.everybody)
                    }.problem shouldBe AcquisitionProblem.RELEASE_REFUSED
                }
                tracking.wantedDao.find(id).shouldBeNull()
                // Nothing changes for the show when it can't be downloaded.
                val site = sites.add(FakeSite("site")).has(match("Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP", 1))
                site.load = { magnet(OTHER_HASH) }
                failureOf {
                    searches.download(found.id, DownloadReleaseBody(hash(1), episodeOrder = "order1"), tracking.everybody)
                }.problem shouldBe AcquisitionProblem.RELEASE_NOT_LOADED
                tracking.wantedDao
                    .find(id)
                    ?.title
                    ?.confirmedOrder
                    .shouldBeNull()
                site.load = { magnet(it.infoHash!!) }
                val body = DownloadReleaseBody(hash(1), episodeOrder = "order1")
                val row = tracking.row(searches.download(found.id, body, tracking.everybody).id)
                row.startedBy shouldBe AcquisitionStart.SEARCH_RESULT
                // It keeps this one when somebody chooses another for the show.
                row.episodeOrder shouldBe "order1"
                tracking.dao.findItems(row.id).map { it.metadataId.value } shouldBe listOf("show-s1e2")
                tracking.wantedDao
                    .find(id)
                    ?.title
                    ?.confirmedOrder shouldBe "order1"
            }
        }

        test("a file with more episodes can only stay next to the new one") {
            setUp().run {
                addShow()
                val episodes = listOf("show-s1e1", "show-s1e2").map(::MetadataId)
                tracking.library.addFile(episodes, MetadataId("show"))
                sites.add(FakeSite("site")).has(match("Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP", 1))
                val found = findAll(SearchReleasesBody(targetOf("show-s1e1")))
                found.releases.single().run {
                    refusals.map { it.reason } shouldContain RefusalReason.FILE_HAS_MORE_EPISODES
                    needsToKeepOthers.shouldBeTrue()
                    canDownload.shouldBeTrue()
                    replacesFiles.shouldBeFalse()
                }
                val body = DownloadReleaseBody(hash(1), ignoresRefusals = true)
                failureOf { searches.download(found.id, body, tracking.everybody) }.problem shouldBe AcquisitionProblem.RELEASE_REFUSED
                val target = AcquisitionTarget(MetadataId("show-s1e1"), keepsOthers = true)
                val row = tracking.row(searches.download(found.id, DownloadReleaseBody(hash(1), target), tracking.everybody).id)
                row.keepsOthers shouldBe true
                searchDao.find(row.searchId.shouldNotBeNull())?.keepsOthers shouldBe true
            }
        }

        context("files that somebody added") {
            suspend fun SearchFixture.addFile(
                id: String,
                showId: String? = null,
            ): MediaLinkId {
                val file = tracking.library.addFile(MetadataId(id), showId?.let(::MetadataId))
                db.execute("UPDATE media_link SET size_bytes = 1000, modified_at = 5000 WHERE id = ?", file.value)
                return file
            }

            val episodes = SearchReleasesBody(targetOf("show-s1e1"))
            val season = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"

            test("say nothing against a release, but are only replaced when the person agrees") {
                setUp().run {
                    addMovie()
                    val file = addFile("movie")
                    sites.add(FakeSite("site")).has(match(MOVIE, 1))
                    val found = findAll(movie)
                    found.files.shouldNotBeNull().single().run {
                        id shouldBe file
                        name shouldBe file.value
                        isOwn.shouldBeTrue()
                    }
                    found.releases.single().run {
                        refusals.map { it.reason } shouldContain RefusalReason.FILE_NOT_BOUND
                        isSuitable.shouldBeTrue()
                        filesToConfirm shouldBe listOf(file)
                    }
                    for (body in listOf(DownloadReleaseBody(hash(1)), DownloadReleaseBody(hash(1), ignoresRefusals = true))) {
                        failureOf { searches.download(found.id, body, tracking.everybody) }.run {
                            problem shouldBe AcquisitionProblem.RELEASE_REFUSED
                            refused.shouldNotBeNull().files.map { it.id } shouldBe listOf(file)
                            refused.release.filesToConfirm shouldBe listOf(file)
                        }
                    }
                    val row = tracking.row(
                        searches
                            .download(
                                found.id,
                                DownloadReleaseBody(hash(1), replacedFiles = found.files.orEmpty()),
                                tracking.everybody,
                            ).id,
                    )
                    row.presentFiles.orEmpty().map { it.id to it.isAgreed } shouldBe listOf(file to true)
                    // Nothing else takes its place when it fails, as the person has only agreed to this one.
                    row.startedBy shouldBe AcquisitionStart.USER
                }
            }

            test("a file that has come since the question isn't replaced") {
                setUp().run {
                    addMovie()
                    val file = addFile("movie")
                    sites.add(FakeSite("site")).has(match(MOVIE, 1))
                    val found = findAll(movie)
                    val other = addFile("movie")
                    for (ignores in listOf(false, true)) {
                        val body = DownloadReleaseBody(hash(1), ignoresRefusals = ignores, replacedFiles = found.files.orEmpty())
                        failureOf { searches.download(found.id, body, tracking.everybody) }
                            .refused
                            .shouldNotBeNull()
                            .files
                            .map { it.id } shouldContainExactlyInAnyOrder listOf(file, other)
                    }
                    tracking.dao.findEntries(ContentAccess.All).shouldBeEmpty()
                }
            }

            test("the file of the searched episode isn't replaced by a season without a question") {
                setUp().run {
                    addShow()
                    val file = addFile("show-s1e1", "show")
                    sites.add(FakeSite("site")).has(match(season, 1))
                    val found = findAll(episodes)
                    found.releases.single().run {
                        isSuitable.shouldBeTrue()
                        filesToConfirm shouldBe listOf(file)
                    }
                    failureOf { searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody) }.problem shouldBe
                        AcquisitionProblem.RELEASE_REFUSED
                }
            }

            for (replaces in listOf(false, true)) {
                test(if (replaces) "a season replaces only those that the person has named" else "a season leaves them") {
                    setUp().run {
                        addShow(episodes = 4)
                        val files = listOf("show-s1e2", "show-s1e3").map { addFile(it, "show") }
                        sites.add(FakeSite("site")).has(match(season, 1))
                        val found = findAll(SearchReleasesBody(targetOf("show-s1")))
                        found.releases.single().run {
                            refusals.shouldBeEmpty()
                            filesToConfirm.shouldBeEmpty()
                            keptFiles shouldContainExactlyInAnyOrder files
                        }
                        val agreed = files.take(if (replaces) 1 else 0)
                        val body = DownloadReleaseBody(hash(1), replacedFiles = found.files.orEmpty().filter { it.id in agreed })
                        val row = tracking.row(searches.download(found.id, body, tracking.everybody).id)
                        row.presentFiles
                            .orEmpty()
                            .filter { it.isAgreed }
                            .map { it.id } shouldBe agreed
                        tracking.dao.findItems(row.id) shouldHaveSize 2 + agreed.size
                    }
                }
            }

            test("a file that was exchanged since the question isn't replaced") {
                setUp().run {
                    addMovie()
                    val file = addFile("movie")
                    sites.add(FakeSite("site")).has(match(MOVIE, 1))
                    val found = findAll(movie)
                    db.execute("UPDATE media_link SET size_bytes = 2000 WHERE id = ?", file.value)
                    for (ignores in listOf(false, true)) {
                        val body = DownloadReleaseBody(hash(1), ignoresRefusals = ignores, replacedFiles = found.files.orEmpty())
                        failureOf { searches.download(found.id, body, tracking.everybody) }
                            .refused
                            .shouldNotBeNull()
                            .files
                            .single()
                            .sizeBytes shouldBe 2_000
                    }
                    tracking.dao.findEntries(ContentAccess.All).shouldBeEmpty()
                }
            }

            test("one that the server has added is only replaced with a question when a person keeps it") {
                setUp().run {
                    val version = tracking.addWantedMovie().id
                    WantedItemDao(db).update(version, MetadataId("movie")) { it.copy(keepsFile = true) }
                    val file = addFile("movie")
                    MediaLinkReleaseDao(db).save(MediaLinkReleaseRow(file, version, origin = ReleaseOrigin.IMPORTED))
                    sites.add(FakeSite("site")).has(match(MOVIE, 1))
                    val found = findAll(movie)
                    found.releases.single().run {
                        refusals.map { it.reason } shouldContain RefusalReason.FILE_KEPT
                        filesToConfirm shouldBe listOf(file)
                    }
                    failureOf { searches.download(found.id, DownloadReleaseBody(hash(1)), tracking.everybody) }.problem shouldBe
                        AcquisitionProblem.RELEASE_REFUSED
                    val body = DownloadReleaseBody(hash(1), replacedFiles = found.files.orEmpty())
                    tracking.row(searches.download(found.id, body, tracking.everybody).id).presentFiles.orEmpty().single().run {
                        isAgreed shouldBe true
                        wasKept shouldBe true
                    }
                }
            }
        }

        test("the languages are always known when the title is") {
            setUp().run {
                addMovie()
                addNames("movie", language = "eng")
                sites.add(FakeSite("site")).has(match(MOVIE, 1), match(MOVIE.replace("1080p", "GERMAN.1080p"), 2))
                findAll(movie).releases.associate { it.id to it.languages } shouldBe
                    mapOf(hash(1) to listOf("eng"), hash(2) to listOf("deu"))
                findAll(SearchReleasesBody(text = "river"))
                    .releases
                    .first { it.id == hash(1) }
                    .languages
                    .shouldBeEmpty()
            }
        }

        test("a user who has lost the access doesn't get more of a search") {
            setUp().run {
                addMovie()
                sites.add(FakeSite("site")).has(match(MOVIE, 1))
                val titled = findAll(movie).id
                val free = findAll(SearchReleasesBody(text = "river")).id
                val limited = Requester(null, ContentAccess(libraryIds = emptySet()))
                failureOf { searches.find(titled, limited) }.problem shouldBe AcquisitionProblem.SEARCH_NOT_FOUND
                failureOf { searches.download(titled, DownloadReleaseBody(hash(1)), limited) }.problem shouldBe
                    AcquisitionProblem.SEARCH_NOT_FOUND
                failureOf { searches.find(free, limited) }.problem shouldBe AcquisitionProblem.LIBRARY_NOT_ALLOWED
            }
        }

        test("searches of others don't take the place of one") {
            setUp().run {
                addMovie()
                val own = searches.start(movie, tracking.everybody).id
                val other = Requester(UserId("user"), ContentAccess.All)
                repeat(21) { searches.start(movie, other) }
                searches.find(own, tracking.everybody).id shouldBe own
            }
        }

        test("two that are chosen at the same time are downloaded once") {
            for (isUsenet in listOf(false, true)) {
                for (numbers in listOf(1 to 1, 1 to 2)) {
                    withClue("$isUsenet $numbers") {
                        db.deleteFrom(ACQUISITION).execute()
                        SearchFixture(db).run {
                            tracking.addClient(if (isUsenet) DownloadClientType.SABNZBD else DownloadClientType.QBITTORRENT)
                            if (tracking.metadataDao.find(MetadataId("movie")) == null) addMovie() else tracking.addTitle()
                            val site = sites.add(FakeSite("site", if (isUsenet) ReleaseProtocol.USENET else ReleaseProtocol.TORRENT))
                            site.has(*(1..2).map { match("$MOVIE$it", it.takeIf { !isUsenet }) }.toTypedArray())
                            val haveOpened = CompletableDeferred<Unit>()
                            site.load = {
                                if (site.opened.size == 2) haveOpened.complete(Unit)
                                haveOpened.await()
                                if (isUsenet) NZB else magnet(it.infoHash!!)
                            }
                            val found = findAll(movie)
                            val ids = found.releases.sortedBy { it.title }.map { it.id }
                            val results = coroutineScope {
                                numbers
                                    .toList()
                                    .map { number ->
                                        async {
                                            val body = DownloadReleaseBody(ids[number - 1])
                                            runCatching { searches.download(found.id, body, tracking.everybody) }
                                        }
                                    }.awaitAll()
                            }
                            results.count { it.isSuccess } shouldBe 1
                            val error = results.firstNotNullOf { it.exceptionOrNull() }
                            (error as AcquisitionException).problem shouldBe AcquisitionProblem.ALREADY_DOWNLOADING
                            tracking.dao.findEntries(ContentAccess.All) shouldHaveSize 1
                        }
                    }
                }
            }
        }
    })
