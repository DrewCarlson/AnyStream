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
package anystream.presentation.requests

import anystream.models.MediaKind
import anystream.models.RefusalReason
import anystream.models.RequestIssue
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.WantedState
import anystream.models.api.MediaRequest
import anystream.models.api.WantedStatus
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class RequestTextTest :
    FunSpec({
        val march = Instant.parse("2027-03-12T00:00:00Z")
        val now = Instant.parse("2027-01-20T10:00:00Z")

        fun MediaRequest.text(zone: TimeZone = TimeZone.UTC) = status(now, zone)?.text

        fun show(
            progress: RequestProgress,
            due: Int = 10,
            here: Int = 0,
            upcoming: Int = 0,
            fraction: Float? = null,
            secondsLeft: Long? = null,
            availableAt: Instant? = null,
            isPromised: Boolean = false,
        ) = request(
            kind = MediaKind.TV,
            season = 5,
            progress = progress,
            due = due,
            here = here,
            upcoming = upcoming,
            fraction = fraction,
            secondsLeft = secondsLeft,
            availableAt = availableAt,
            isPromised = isPromised,
        )

        test("users read how far their request is") {
            request(progress = RequestProgress.WAITING_FOR_APPROVAL).text() shouldBe "Waiting for approval"
            request(progress = RequestProgress.SEARCHING).text() shouldBe "Looking for a download"
            request(progress = RequestProgress.NOT_FOUND_YET).text() shouldBe "Not found yet. The server keeps looking."
            request(progress = RequestProgress.PAUSED).text() shouldBe "Downloads are paused"
            request(progress = RequestProgress.STARTING).text() shouldBe "Starting the download"
            request(progress = RequestProgress.IMPORTING).text() shouldBe "Adding to your library"
            request(progress = RequestProgress.PROBLEM).text() shouldBe "An administrator needs to look into it."
            request(progress = RequestProgress.PROBLEM).status(hasFailed = true)?.text shouldBe
                "Download failed. An administrator needs to look into it."
            request(progress = RequestProgress.READY).text() shouldBe "Ready to watch"
            request(progress = RequestProgress.ENDED).text() shouldBe "No longer available"
            request(progress = null).text().shouldBeNull()

            val loading = request(progress = RequestProgress.DOWNLOADING, fraction = 0.43f, secondsLeft = 720).status().shouldNotBeNull()
            loading.text shouldBe "Downloading · 43% · 12 min left"
            loading.progress shouldBe 0.43f
            val denied = request(progress = RequestProgress.DENIED, answer = "Too long").status().shouldNotBeNull()
            denied.text shouldBe "Denied"
            denied.detail shouldBe "Too long"
        }

        test("a date is only promised when the server downloads it then") {
            val movie = request(progress = RequestProgress.NOT_RELEASED, availableAt = march, isPromised = true)
            movie.text() shouldBe "Will be downloaded when it's released · March 12"
            // Episodes have a day, which is the same everywhere.
            val west = TimeZoneContext.System.get("America/New_York")
            show(RequestProgress.NOT_RELEASED, due = 0, availableAt = march, isPromised = true).text(west) shouldBe
                "Will be downloaded when it airs · March 12"
            request(progress = RequestProgress.NOT_RELEASED, availableAt = march).text() shouldBe "Not released yet"
            request(progress = RequestProgress.NOT_RELEASED, isPromised = true).text() shouldBe "Not released yet"
        }

        test("as soon as a part of a show is here, its status begins with how much") {
            show(RequestProgress.NOT_FOUND_YET, here = 9).text() shouldBe
                "9 of 10 episodes · Not found yet. The server keeps looking."
            show(RequestProgress.DOWNLOADING, here = 7, fraction = 0.8f).text() shouldBe "7 of 10 episodes · Downloading · 80%"
            show(RequestProgress.DOWNLOADING, fraction = 0.8f).text() shouldBe "Downloading · 80%"
            show(RequestProgress.INCOMPLETE, here = 7).text() shouldBe "7 of 10 episodes are here"
            show(RequestProgress.READY, due = 7, here = 7).text() shouldBe "Ready to watch · 7 episodes"
            show(RequestProgress.READY, due = 7, here = 7, upcoming = 3).text() shouldBe "7 episodes · 3 more haven't aired yet"
            show(RequestProgress.READY, due = 1, here = 1, upcoming = 1).text() shouldBe "1 episode · 1 more hasn't aired yet"
        }

        test("those who manage downloads read why it doesn't go on") {
            fun text(
                issue: RequestIssue,
                status: WantedStatus? = null,
            ) = issue.text(listOf(anna), status, MediaKind.MOVIE)
            text(RequestIssue.NO_LIBRARY) shouldBe "Anna doesn't have access to a library for this title."
            RequestIssue.NO_LIBRARY.text(listOf(anna, ben), null, MediaKind.MOVIE) shouldBe
                "Anna and Ben don't have access to a library for this title."
            text(RequestIssue.NOT_ALLOWED) shouldBe "This title is above Anna's age limit."
            text(RequestIssue.NO_ACCESS) shouldBe "Anna doesn't have access to the server anymore."
            text(RequestIssue.INCOMPLETE) shouldBe "The server isn't looking for it."
            RequestIssue.INCOMPLETE.text(listOf(anna), null, MediaKind.TV) shouldBe "Some episodes are missing."
            val seen = WantedStatus(WantedState.MISSING, seenCount = 12, topReason = RefusalReason.TOO_LARGE)
            text(RequestIssue.NOTHING_SUITABLE, seen) shouldBe "12 releases found, none suitable. Most are too large."
            text(RequestIssue.NOTHING_SUITABLE) shouldBe "None of the releases is suitable."
        }

        test("the row says who has asked and when it was denied before") {
            val item = toReview(request(createdAt = now - 1.days), requesters = listOf(anna, ben, anna))
            item.askedText(now, TimeZone.UTC) shouldBe "Anna and 2 more · yesterday"
            item.request.askedText(now, TimeZone.UTC) shouldBe "Requested yesterday"
            request(createdAt = march).askedText(march + 5.days, TimeZone.UTC) shouldBe "Requested on March 12"
            item.deniedText(now, TimeZone.UTC).shouldBeNull()
        }

        test("a problem that nobody knows has the general text") {
            RequestProblem.ALREADY_DECIDED.reviewText(emptyList(), "Failed") shouldBe
                "Somebody else has already decided about this request."
            null.reviewText(emptyList(), "Failed") shouldBe "Failed"
        }

        test("one message tells what has become of the requests") {
            fun news(
                news: RequestNews,
                id: Int = 1,
                progress: RequestProgress = RequestProgress.READY,
                answer: String? = null,
            ) = request(id, metadataId = "m$id", progress = progress, answer = answer, news = news, newsAt = start + id.minutes)

            fun notice(vararg requests: MediaRequest) = requests.toList().toNotice(start)
            notice(news(RequestNews.APPROVED, progress = RequestProgress.DOWNLOADING)).shouldNotBeNull().run {
                title shouldBe "\"Dune\" was approved"
                text shouldBe "It's downloading now"
                opens shouldBe Routes.Details(anystream.models.MetadataId("m1"))
            }
            notice(news(RequestNews.APPROVED, progress = RequestProgress.IMPORTING))?.text.shouldBeNull()
            notice(news(RequestNews.DENIED, progress = RequestProgress.DENIED, answer = "Too long")).shouldNotBeNull().run {
                title shouldBe "\"Dune\" was denied"
                text shouldBe "Too long"
                opens shouldBe Routes.Requests
            }
            notice(news(RequestNews.ENDED))?.title shouldBe "\"Dune\" is no longer available"
            notice(news(RequestNews.READY), news(RequestNews.DENIED, id = 3)).shouldNotBeNull().run {
                title shouldBe "2 updates to your requests"
                opens shouldBe Routes.Requests
                until shouldBe start + 3.minutes
            }
            listOf(news(RequestNews.READY)).toNotice(start + 1.minutes).shouldBeNull()
            val show = request(
                kind = MediaKind.TV,
                season = 5,
                progress = RequestProgress.DOWNLOADING,
                due = 10,
                here = 3,
                news = RequestNews.READY,
                newsAt = start + 1.minutes,
            )
            notice(show)?.text shouldBe "Season 5 · 3 of 10 episodes"
        }

        test("a tab counts everything behind it, and says what it is") {
            libraryBadge(3, 1) shouldBe TabBadge("4", "New episodes: 3. Requests: 1")
            serverBadge(1, 2) shouldBe TabBadge("3", "Needs attention: 1. Requests: 2")
            libraryBadge(null, 2) shouldBe TabBadge("2", "Requests: 2")
            serverBadge(0, 0).shouldBeNull()
        }
    })
