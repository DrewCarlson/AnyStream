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

import anystream.acquisition.tracking.targetOf
import anystream.acquisition.wanted.RequestChoiceException
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.RequestIssue
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionTarget
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchReleasesBody
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

private const val FIRST = "Quiet.River.2024.1080p.WEB-DL.x264-FIRST"
private const val SECOND = "Quiet.River.2024.1080p.WEB-DL.x264-SECOND"
private const val EPISODE_1 = "Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP"
private const val SEASON = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"

/** Somebody chooses the release for a request by hand. */
class RequestChoiceTest :
    FunSpec({
        val db by bindTestDatabase()

        class Fixture {
            val base = SearchFixture(db)
            val requests = base.requests
            val site = FakeSite("site")

            suspend fun downloads(): List<AcquisitionRow> =
                base.tracking.dao
                    .findEntries(ContentAccess.All, AcquisitionState.entries.toSet())
                    .map { it.acquisition }
                    .sortedBy { it.id.value }

            /** A request that is prepared, but that nobody has decided about. */
            suspend fun ask(
                titleId: String = "movie",
                season: Int? = null,
                user: String = "user",
            ): MediaRequestRow {
                val kind = if (titleId == "movie") MediaKind.MOVIE else MediaKind.TV
                val request = requests.ask(titleId, season, user, kind)
                requests.prepare(request.id!!)
                return requests.request(request.id!!)
            }

            suspend fun search(
                version: WantedVersionRow,
                vararg episodes: String,
            ): ReleaseSearchInfo {
                val target = targetOf(version.metadataId.value, *episodes)
                return base.findAll(SearchReleasesBody(AcquisitionTarget(target.metadataId, target.episodeIds, versionId = version.id)))
            }

            suspend fun download(
                found: ReleaseSearchInfo,
                title: String,
                vararg ids: MediaRequestRow,
            ) {
                val release = found.releases.find { it.title == title }.shouldNotBeNull()
                val body = DownloadReleaseBody(release.id, requestIds = ids.map { it.id!! }.toSet())
                base.searches.download(found.id, body, base.tracking.everybody)
            }

            suspend fun checkRefused(download: suspend () -> Unit) {
                shouldThrow<RequestChoiceException> { download() }.problem shouldBe RequestProblem.ALREADY_DECIDED
            }
        }

        suspend fun movie(): Fixture =
            Fixture().apply {
                base.setUp()
                base.addMovie()
                base.sites.add(site).has(match(FIRST, 1) { seeders = 900 }, match(SECOND, 2) { seeders = 20 })
            }

        suspend fun show(): Fixture =
            Fixture().apply {
                base.setUp()
                base.addShow()
                base.sites.add(site).has(match(EPISODE_1, 1), match(SEASON, 2) { sizeBytes = 6_000_000_000 })
            }

        test("the request of a chosen release starts without letting the server download anything else") {
            movie().run {
                val request = ask()
                download(search(requests.version(request)), FIRST, request)
                downloads().single().chosenBy shouldBe ChosenBy.PERSON
                requests.request(request.id!!).run {
                    state shouldBe RequestState.STARTING
                    chosenAt.shouldNotBeNull()
                    grantedAt.shouldBeNull()
                }
                base.tracking.itemDao
                    .findByVersions(listOf(request.versionId!!))
                    .single()
                    .requestGrantedAt
                    .shouldBeNull()
            }
        }

        test("nothing is loaded for a request that was denied, or is for something else") {
            movie().run {
                base.tracking.addMovie("other", title = "Other Movie", year = 2024)
                val request = ask()
                val other = requests.ask("other", user = "other")
                requests.prepare(other.id!!)
                val found = search(requests.version(request))
                checkRefused { download(found, FIRST, requests.request(other.id!!)) }
                checkRefused { download(found, FIRST, request, requests.request(other.id!!)) }
                requests.deny(request.id!!)
                checkRefused { download(found, FIRST, request) }
                site.opened.shouldBeEmpty()
                downloads().shouldBeEmpty()
                requests.request(other.id!!).state shouldBe RequestState.OPEN
            }
        }

        test("a request that is denied while the release is loaded gets no download") {
            movie().run {
                val request = ask()
                val load = site.load
                site.load = { release -> load(release).also { requests.deny(request.id!!).failures.size shouldBe 0 } }
                checkRefused { download(search(requests.version(request)), FIRST, request) }
                site.opened shouldHaveSize 1
                downloads().shouldBeEmpty()
                requests.request(request.id!!).run {
                    state shouldBe RequestState.DENIED
                    chosenAt.shouldBeNull()
                }
            }
        }

        test("of two users, one is denied while the release is loaded, and it's still for the other one") {
            movie().run {
                val first = ask(user = "first")
                val second = ask(user = "second")
                val load = site.load
                site.load = { release -> load(release).also { requests.deny(first.id!!) } }
                download(search(requests.version(first)), FIRST, first, second)
                downloads() shouldHaveSize 1
                requests.request(first.id!!).state shouldBe RequestState.DENIED
                requests.request(second.id!!).state shouldBe RequestState.STARTING
            }
        }

        test("a release that failed is followed by the next one, and the request is open again when there is none") {
            movie().run {
                val id = ask().id!!
                download(search(requests.version(requests.request(id))), FIRST, requests.request(id))
                requests.downloads.reopen(id).shouldBeNull()
                base.clock.advance(1.minutes)
                base.fail(downloads().single().id, AcquisitionReason.WRONG_QUALITY)
                // Another one is still looked for.
                requests.downloads.reopen(id).shouldBeNull()
                base.next.run()
                downloads() shouldHaveSize 2
                requests.downloads.reopen(id).shouldBeNull()
                base.clock.advance(1.minutes)
                base.fail(downloads().last().id, AcquisitionReason.WRONG_QUALITY)
                repeat(2) { base.next.run() }
                requests.downloads.reopen(id).shouldNotBeNull().run {
                    state shouldBe RequestState.OPEN
                    issue shouldBe RequestIssue.DOWNLOAD_FAILED
                }
                downloads() shouldHaveSize 2
            }
        }

        for (isWhileLoading in listOf(false, true)) {
            test("nothing takes the place of a chosen release once the request is denied, while it's loaded: $isWhileLoading") {
                movie().run {
                    val request = ask()
                    download(search(requests.version(request)), FIRST, request)
                    base.fail(downloads().single().id, AcquisitionReason.WRONG_QUALITY)
                    if (isWhileLoading) {
                        val load = site.load
                        site.load = { release -> load(release).also { requests.deny(request.id!!).failures.size shouldBe 0 } }
                    } else {
                        requests.deny(request.id!!).failures.size shouldBe 0
                    }
                    repeat(2) { base.next.run() }
                    requests.request(request.id!!).state shouldBe RequestState.DENIED
                    downloads() shouldHaveSize 1
                }
            }
        }

        test("nothing takes the place of a release that was chosen before another one, once the request is denied") {
            movie().run {
                val request = ask()
                val found = search(requests.version(request))
                download(found, FIRST, request)
                base.fail(downloads().single().id, AcquisitionReason.WRONG_QUALITY)
                base.clock.advance(1.minutes)
                // Chosen again, which didn't work out either.
                requests.dao.move(
                    listOf(request.id!!),
                    setOf(RequestState.STARTING),
                    base.clock.now(),
                ) { it.copy(chosenAt = base.clock.now()) }
                requests.deny(request.id!!).failures.size shouldBe 0
                repeat(2) { base.next.run() }
                downloads() shouldHaveSize 1
            }
        }

        for (isWhileLoading in listOf(false, true)) {
            test("nothing takes the place of a chosen release when the user is turned off, while it's loaded: $isWhileLoading") {
                movie().run {
                    val request = ask()
                    download(search(requests.version(request)), FIRST, request)
                    base.fail(downloads().single().id, AcquisitionReason.WRONG_QUALITY)
                    if (isWhileLoading) {
                        val load = site.load
                        site.load = { release -> load(release).also { requests.turnOff("user") } }
                    } else {
                        requests.turnOff("user")
                    }
                    repeat(2) { base.next.run() }
                    downloads() shouldHaveSize 1
                }
            }
        }

        test("a request with a grant isn't opened again") {
            movie().run {
                val request = requests.askAndApprove("movie")
                requests.downloads.reopen(request.id!!).shouldBeNull()
                requests.request(request.id!!).state shouldBe RequestState.STARTING
            }
        }

        test("a season can only be chosen for requests that ask for it") {
            show().run {
                val other = ask("show", season = 2, user = "other")
                val request = ask("show", season = 1)
                val found = search(requests.version(request), "show-s1e1", "show-s1e2", "show-s1e3")
                checkRefused { download(found, SEASON, other) }
                site.opened.shouldBeEmpty()
                download(found, SEASON, request)
                requests.request(request.id!!).state shouldBe RequestState.STARTING
                requests.request(other.id!!).state shouldBe RequestState.OPEN
            }
        }

        test("a release of one season is for a request of all episodes") {
            show().run {
                val request = ask("show")
                download(search(requests.version(request), "show-s1e1"), EPISODE_1, request)
                downloads() shouldHaveSize 1
                requests.request(request.id!!).state shouldBe RequestState.STARTING
            }
        }

        test("nothing changes when the requests aren't named") {
            movie().run {
                val request = ask()
                download(search(requests.version(request)), FIRST)
                downloads() shouldHaveSize 1
                requests.request(request.id!!).state shouldBe RequestState.OPEN
            }
        }
    })
