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
package anystream.presentation.server

import anystream.models.AutomationMode
import anystream.models.AvailabilityBasis
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.StartObstacle
import anystream.models.SuggestReason
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.AutomationCounts
import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.LeftOutItem
import anystream.models.api.MonitoringPreview
import anystream.models.api.WantedCount
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val now = Instant.parse("2027-02-10T12:00:00Z")
private val zone = TimeZone.UTC

class WantedTextTest :
    FunSpec({
        fun WantedStatus.shown(managedBy: String? = null) = details(managedBy, now, zone)

        test("a missing movie tells the next search and what was seen") {
            WantedStatus(
                state = WantedState.MISSING,
                nextSearchAt = now + 18.hours,
                seenCount = 14,
                topReason = RefusalReason.TOO_SMALL,
            ).shown() shouldContainExactly listOf("Not found yet", "Next search tomorrow at 6:00", "14 releases seen, most are too small")
            WantedStatus(WantedState.MISSING, nextSearchAt = now + 6.hours, lastSearchAt = now).shown() shouldContainExactly
                listOf("Not found yet", "Next search at 18:00", "No releases seen")
            WantedStatus(WantedState.MISSING, nextSearchAt = now - 1.hours, seenCount = 1, topReason = RefusalReason.TOO_SMALL)
                .shown() shouldContainExactly listOf("Not found yet", "Next search soon", "1 release seen")
        }

        test("a search without an answer isn't one without releases") {
            WantedStatus(WantedState.MISSING, seenCount = 3, isUnanswered = true).shown() shouldBe
                listOf("Not found yet", "The sites couldn't be reached")
        }

        test("a better file is named with both qualities") {
            WantedStatus(WantedState.UPGRADE_POSSIBLE, presentQuality = "720p WEB-DL", targetQuality = "1080p Blu-ray").shown() shouldBe
                listOf("Better file possible", "720p WEB-DL at the moment, wanted is 1080p Blu-ray")
            WantedStatus(WantedState.UPGRADE_POSSIBLE).shown() shouldBe listOf("Better file possible")
        }

        test("a video that the library doesn't know is told instead of a release that waits") {
            WantedStatus(WantedState.WAITING, topReason = RefusalReason.UNKNOWN_FILE).shown() shouldBe
                listOf("Its folder has a video that isn't in your library yet", "Scan the library")
        }

        test("a movie that isn't searched has the same date as on its page") {
            val key = WantedKey(WantedVersionId("v"), MetadataId("m"))
            val date = Instant.parse("2090-03-12T12:00:00Z")
            LeftOutItem(key, "Varnholm", RefusalReason.NOT_AVAILABLE_YET, date, AvailabilityBasis.HOME_RELEASE).text shouldBe
                "Expected March 12, 2090"
            LeftOutItem(key, "Varnholm", RefusalReason.NOT_AVAILABLE_YET, date).text shouldBe "Expected around March 2090"
        }

        test("a server that searches nothing names no time of the next search") {
            listOf(StartObstacle.OFF, StartObstacle.PAUSED, StartObstacle.STOPPED, StartObstacle.CLOCK_WRONG).forEach { obstacle ->
                WantedStatus(WantedState.MISSING, nextSearchAt = now + 6.hours, obstacle = obstacle).shown() shouldBe
                    listOf("Not found yet")
            }
        }

        test("a found release is shown with why it isn't downloaded") {
            val suggestion = WantedSuggestion(
                searchId = ReleaseSearchId("s"),
                releaseTitle = "Varnholm.2020.1080p",
                quality = "1080p WEB-DL",
                sizeBytes = 6_200_000_000,
                foundAt = now,
            )
            WantedStatus(WantedState.SUGGESTED, suggestion = suggestion).shown() shouldBe
                listOf("Suggested", "1080p WEB-DL, 6.2 GB")
            WantedStatus(WantedState.SUGGESTED, suggestion = suggestion, suggestsBecause = SuggestReason.CANCELLED).shown() shouldBe
                listOf("Suggested", "1080p WEB-DL, 6.2 GB", "Its automatic download was removed")
            val withThanks = WantedSuggestion(ReleaseSearchId("s"), "Varnholm.2020.1080p", foundAt = now, needsThanks = true)
            WantedStatus(WantedState.SUGGESTED, suggestion = withThanks).shown() shouldBe
                listOf("Suggested", "A release was found", "The site needs thanks for downloads, which are off in its settings")
            WantedStatus(WantedState.WAITING, suggestion = suggestion, waitsUntil = now + 6.hours).shown() shouldBe
                listOf("1080p found", "Waiting for a better release until 18:00")
            WantedStatus(WantedState.WAITING, suggestion = suggestion, waitsUntil = now + 30.minutes).shown() shouldBe
                listOf("1080p found", "Waiting for a better release until 12:30")
            listOf(null, now - 1.hours).forEach { end ->
                WantedStatus(WantedState.WAITING, suggestion = suggestion, waitsUntil = end).shown() shouldBe
                    listOf("1080p found", "Waiting to be downloaded")
            }
        }

        test("what was missing before is explained without saying when that was chosen") {
            val suggestion = WantedSuggestion(
                searchId = ReleaseSearchId("s"),
                releaseTitle = "Varnholm.2020.1080p",
                quality = "1080p WEB-DL",
                sizeBytes = 6_200_000_000,
                foundAt = now,
            )
            WantedStatus(WantedState.SUGGESTED, suggestion = suggestion, suggestsBecause = SuggestReason.EXISTING).shown() shouldBe
                listOf("Suggested", "1080p WEB-DL, 6.2 GB", "Was already missing, so it isn't downloaded automatically")
        }

        test("a date is only exact when it's known to be") {
            WantedStatus(WantedState.NOT_RELEASED, availableAt = now + 30.days).availabilityText(now, zone) shouldBe "Expected around March"
        }

        test("monitoring several movies says what follows from it") {
            MonitoringPreview(missingCount = 3, upgradeCount = 2, missingBytes = 24_500_000_000).sentences(5, AutomationMode.ON) shouldBe
                listOf("3 are missing, about 24.5 GB.", "2 could get a better file.", AutomationMode.ON.effect)
            MonitoringPreview(missingCount = 1).sentences(1, AutomationMode.SUGGEST) shouldBe
                listOf("It's missing.", "Automatic downloads are set to Suggest, so you choose each release yourself.")
            // One that isn't released yet isn't in the library either.
            MonitoringPreview().sentences(1, mode = null) shouldBe listOf("Nothing is missing at the moment.")
        }

        test("files that could be better are counted") {
            AutomationPreview().upgradeText.shouldBeNull()
            AutomationPreview(upgradeCount = 1).upgradeText shouldBe
                "1 movie or episode in your library could get a better file. Its file is replaced when one is found."
            AutomationPreview(upgradeCount = 400).upgradeText shouldBe
                "400 movies and episodes in your library could get a better file. Theirs are replaced when one is found."
        }

        test("a movie that isn't released yet tells how sure its date is") {
            fun expected(
                date: Instant?,
                basis: AvailabilityBasis,
            ) = WantedStatus(WantedState.NOT_RELEASED, availableAt = date, basis = basis).availabilityText(now, zone)
            expected(now + 30.days, AvailabilityBasis.HOME_RELEASE) shouldBe "Expected March 12"
            expected(now + 30.days, AvailabilityBasis.ESTIMATED) shouldBe "Expected around March"
            expected(now + 365.days, AvailabilityBasis.HOME_RELEASE) shouldBe "Expected February 10, 2028"
            expected(now + 365.days, AvailabilityBasis.ESTIMATED) shouldBe "Expected around February 2028"
            expected(null, AvailabilityBasis.NO_DATE) shouldBe "No release date yet"
            WantedStatus(WantedState.NO_DATE, earlyReleaseAt = now).shown() shouldBe
                listOf("No release date yet", "A release appeared before the expected date")
        }

        test("another program is named, and states of newer servers stay empty") {
            WantedStatus(WantedState.MANAGED_ELSEWHERE).shown("Radarr") shouldBe listOf("Radarr takes care of this movie")
            WantedStatus(state = null).shown().shouldBeEmpty()
            WantedState.entries.forEach { state -> WantedStatus(state).shown().none { it.isBlank() || it.endsWith(".") } shouldBe true }
        }

        test("the day of an episode is the same everywhere") {
            // Dates are stored as the start of the day in UTC.
            val status = WantedStatus(WantedState.NOT_RELEASED, availableAt = Instant.parse("2027-03-12T00:00:00Z"))
            listOf("Pacific/Kiritimati", "Pacific/Pago_Pago", "UTC").forEach { id ->
                status.availabilityText(now, TimeZoneContext.System.get(id), MediaKind.TV) shouldBe "Airs March 12"
            }
            WantedStatus(WantedState.NO_DATE).availabilityText(now, zone, MediaKind.TV) shouldBe "No air date yet"
        }

        test("the row of an episode says why it has no file") {
            fun text(
                state: WantedState,
                hasFile: Boolean = false,
                isSeasonMonitored: Boolean? = true,
            ) = WantedStatus(state).episodeText(hasFile, isSeasonMonitored, now)
            text(WantedState.MISSING) shouldBe "Not found yet"
            text(WantedState.SUGGESTED) shouldBe "Release found"
            text(WantedState.NOT_RELEASED) shouldBe "Not aired yet"
            text(WantedState.NOT_MONITORED) shouldBe "Not monitored"
            // The menu of the season says it once for all of them.
            text(WantedState.NOT_MONITORED, isSeasonMonitored = false).shouldBeNull()
            text(WantedState.COMPLETE, hasFile = true).shouldBeNull()
        }

        test("the episodes of a show are counted, those that need something first") {
            val counts = listOf(
                WantedCount(WantedState.COMPLETE, 60),
                WantedCount(WantedState.SUGGESTED, 1),
                WantedCount(WantedState.MISSING, 3),
            )
            counts.episodeTexts() shouldBe listOf("3 episodes missing", "1 suggested")
            counts.episodeTexts(isLong = false) shouldBe listOf("3 missing", "1 suggested")
            listOf(WantedCount(WantedState.COMPLETE, 60)).episodeTexts().shouldBeEmpty()
        }

        test("what was never searched isn't called not found, and a download can stop the search") {
            val waiting = WantedStatus(WantedState.MISSING, wasSearched = false)
            waiting.details(now = now, zone = zone) shouldBe listOf("Not searched yet")
            waiting.episodeText(hasFile = false, isSeasonMonitored = true) shouldBe "Not searched yet"
            WantedStatus(WantedState.MISSING, wasSearched = true).details(now = now, zone = zone) shouldBe listOf("Not found yet")
            WantedStatus(WantedState.NEEDS_ATTENTION, isSearchPaused = true).details() shouldBe
                listOf("The download needs attention", "The search is paused until it's fixed")
            WantedStatus(WantedState.NEEDS_ATTENTION).details() shouldBe listOf("The download needs attention")
        }

        test("a person who turns on episodes is told how many have aired and what they need") {
            val preview = MonitoringPreview(
                missingCount = 62,
                upgradeCount = 2,
                missingBytes = 90_000_000_000,
                goneCount = 3,
                freeBytes = 1_100_000_000_000,
            )
            preview.airedText shouldBe "62 aired episodes are missing, about 90 GB. 1.1 TB is free."
            preview.otherTexts shouldBe listOf("3 deleted episodes stay away.", "2 episodes could get a better file.")
            MonitoringPreview(missingCount = 1).airedText shouldBe "1 aired episode is missing."
            MonitoringPreview().airedText.shouldBeNull()
        }

        test("a pause tells its end and can be ended, a missing client can't") {
            fun AutomationInfo.shown() = notices(now, zone)
            AutomationInfo(AutomationMode.ON, pausedAt = now, resumeAt = now + 18.hours, pausedBy = "Mia").shown() shouldBe
                listOf(AutomationNotice("Automatic downloads are paused until tomorrow at 6:00 · by Mia", "Resume"))
            AutomationInfo(AutomationMode.ON, stoppedAt = now).shown() shouldBe
                listOf(AutomationNotice("Stopped because several downloads failed or need attention", "Continue"))
            AutomationInfo(AutomationMode.SUGGEST, hasClients = false, fullFolders = listOf("/media")).shown() shouldBe
                listOf(AutomationNotice("No download client is on"), AutomationNotice("Not enough space on /media"))
            AutomationInfo(AutomationMode.OFF, hasClients = false).shown() shouldBe listOf(AutomationNotice("Automatic downloads are off"))
            AutomationInfo(AutomationMode.ON).shown().shouldBeEmpty()
        }

        test("the last day and what is missing are counted") {
            AutomationInfo(AutomationMode.ON).lastDayText().shouldBeNull()
            AutomationInfo(
                AutomationMode.ON,
                lastDay = AutomationCounts(searches = 40, suggestions = 1, downloads = 4),
            ).lastDayText() shouldBe
                "4 downloads · 1 suggestion"
            AutomationPreview(missingCount = 312, missingBytes = 2_500_000_000_000, freeBytes = 1_100_000_000_000).text shouldBe
                "312 monitored movies and episodes are missing, about 2.5 TB. 1.1 TB is free."
            AutomationPreview(missingCount = 1).text shouldBe "1 monitored movie or episode is missing."
        }
    })
