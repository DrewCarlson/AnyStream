/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.server

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ProblemGroupTitle
import anystream.models.api.ProblemGroupView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class ActivityTextTest :
    FunSpec({
        fun group(
            problem: ProblemCode,
            kind: MediaKind = MediaKind.TV,
            processing: Int = 0,
        ) = ProblemGroupView(
            name = "Varnholm",
            libraryId = LibraryId("library"),
            libraryName = "Library",
            mediaKind = kind,
            files = 2,
            problems = mapOf(ProblemCode.IMAGE_FAILED to 1, problem to 2),
            processing = processing,
            title = ProblemGroupTitle(MetadataId("a"), "Varnholm", 2019),
        ).toAttentionGroup("a")

        test("a group has the one action that helps most of its files") {
            val unmatched = group(ProblemCode.NO_MATCH)
            unmatched.actionLabel shouldBe "Choose show"
            unmatched.action shouldBe AttentionAction.CHOOSE_TITLE
            unmatched.details shouldContainExactly listOf("2 files not matched · 1 file missing artwork · Library")
            group(ProblemCode.NEEDS_EPISODE, MediaKind.MOVIE).actionLabel shouldBe "Choose movie"

            val uncertain = group(ProblemCode.UNCERTAIN_MATCH)
            uncertain.action shouldBe AttentionAction.REVIEW_MATCH
            uncertain.matchedTitle shouldBe "Varnholm (2019)"
            uncertain.chooseOtherLabel shouldBe "Choose another show"
            uncertain.chooseEpisodesLabel shouldBe "Choose episodes"
            uncertain.canKeepMatch shouldBe true
            group(ProblemCode.UNCERTAIN_MATCH, MediaKind.MOVIE).chooseEpisodesLabel.shouldBeNull()

            val missing = group(ProblemCode.NEEDS_EPISODE)
            missing.action shouldBe AttentionAction.REVIEW_MATCH
            missing.canKeepMatch shouldBe false

            val unavailable = group(ProblemCode.PATH_UNAVAILABLE)
            unavailable.action shouldBe AttentionAction.TRY_AGAIN
            unavailable.details.last() shouldBe "Couldn't read the folder. Check that it's mounted and readable."
        }

        test("nothing is offered that doesn't help") {
            // There are no titles to choose from.
            val music = group(ProblemCode.NO_MATCH, MediaKind.MUSIC)
            music.action shouldBe AttentionAction.TRY_AGAIN
            music.chooseOtherLabel.shouldBeNull()
            group(ProblemCode.UNSUPPORTED).action.shouldBeNull()
            val processing = group(ProblemCode.NO_MATCH, processing = 2)
            processing.action.shouldBeNull()
            processing.details.last() shouldBe "Processing…"
        }

        test("a pause ends in an hour, in the morning or never") {
            val zone = TimeZoneContext.System.get("Europe/Berlin")
            val now = Instant.parse("2026-01-31T14:20:00Z")
            PauseLength.HOUR.until(now, zone) shouldBe Instant.parse("2026-01-31T15:20:00Z")
            PauseLength.TOMORROW.until(now, zone) shouldBe Instant.parse("2026-02-01T07:00:00Z")
            PauseLength.UNLIMITED.until(now, zone).shouldBeNull()

            fun text(end: String) = pauseEndText(Instant.parse(end), now, zone) { "08:00" }
            text("2026-01-31T15:20:00Z") shouldBe "08:00"
            text("2026-02-01T07:00:00Z") shouldBe "tomorrow, 08:00"
        }

        test("finished work tells what was done and when") {
            val now = Instant.fromEpochSeconds(100_000)

            fun entry(
                kind: ActivityKind,
                done: Int = 0,
                added: Int = 0,
                failed: Int = 0,
            ) = ActivityHistoryEntry(
                id = 1,
                kind = kind,
                libraryName = "Movies",
                result = ActivityResult.DONE,
                done = done,
                added = added,
                failed = failed,
                startedAt = now - 3.hours,
                finishedAt = now - 2.hours,
            ).toRecentActivity(now)
            entry(ActivityKind.SCAN, done = 12, added = 12) shouldBe RecentActivity(1, "Scanned Movies", "12 added · 2 hours ago")
            entry(ActivityKind.PREVIEWS, failed = 4) shouldBe
                RecentActivity(1, "Couldn't create thumbnails for 4 videos", "2 hours ago", hasProblem = true)
        }
    })
