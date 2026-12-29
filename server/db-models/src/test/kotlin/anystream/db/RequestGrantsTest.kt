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
package anystream.db

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.WantedFileState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class RequestGrantsTest :
    FunSpec({
        val grantedAt = ACQUISITION_TIME + 1.hours
        val version = createWantedVersion(MetadataId("show"), LibraryId("shows"))
        val item = createEpisodeItem(version, MetadataId("episode"))

        fun request(season: Int? = null): MediaRequestRow =
            createMediaRequest(UserId("user")).copy(
                id = 1,
                mediaKind = MediaKind.TV,
                season = season,
                state = RequestState.STARTING,
                versionId = version.id,
                grantedAt = grantedAt,
                appliedAt = grantedAt,
            )

        fun season(
            isMonitored: Boolean,
            minutesLater: Int,
            userId: UserId? = UserId("admin"),
        ) = MonitoredSeasonRow(MetadataId("show"), 2, "", isMonitored, grantedAt + minutesLater.minutes, userId)

        fun episode(
            isMonitored: Boolean,
            minutesLater: Int,
        ) = MonitoredEpisodeRow(item.metadataId, MetadataId("show"), isMonitored, grantedAt + minutesLater.minutes, UserId("admin"))

        test("a request covers its season, or all regular ones") {
            RequestGrants(listOf(request(2))).run {
                find(item, 2) shouldBe grantedAt
                find(item, 1).shouldBeNull()
                find(item, 0).shouldBeNull()
                find(item, null).shouldBeNull()
            }
            RequestGrants(listOf(request())).run {
                find(item, 2) shouldBe grantedAt
                find(item, 7) shouldBe grantedAt
                find(item, 0).shouldBeNull()
                find(item, null).shouldBeNull()
            }
        }

        test("the number of a season only counts in the order that it was asked for in") {
            RequestGrants(listOf(request(2)), order = "other").find(item, 2).shouldBeNull()
            RequestGrants(listOf(request(2).copy(episodeOrder = "other"))).find(item, 2).shouldBeNull()
            RequestGrants(listOf(request(2).copy(episodeOrder = "other")), order = "other").find(item, 2) shouldBe grantedAt
            RequestGrants(listOf(request()), order = "other").find(item, 2) shouldBe grantedAt
        }

        test("a file never needs a request, and neither does one that was deleted") {
            val grants = RequestGrants(listOf(request()))
            WantedFileState.entries.filter { it != WantedFileState.NONE }.forEach {
                grants.find(item.copy(fileState = it), 2).shouldBeNull()
            }
        }

        test("a deleted title only comes back when a person has said yes") {
            val byServer = request().copy(needsApproval = false)
            val byPerson = request().copy(id = 2, needsApproval = false, decidedBy = UserId("admin"))
            val deleted = setOf(item.metadataId)
            RequestGrants(listOf(byServer)).find(item, 2) shouldBe grantedAt
            RequestGrants(listOf(byServer), deleted = deleted).find(item, 2).shouldBeNull()
            RequestGrants(listOf(byServer), deleted = setOf(MetadataId("other"))).find(item, 2) shouldBe grantedAt
            RequestGrants(listOf(byServer, byPerson), deleted = deleted).find(item, 2) shouldBe grantedAt
            RequestGrants(listOf(request()), deleted = deleted).find(item, 2) shouldBe grantedAt
        }

        test("the newest grant of the same version counts, once it was applied") {
            val newer = request().copy(id = 2, grantedAt = grantedAt + 5.minutes, appliedAt = grantedAt + 5.minutes)
            RequestGrants(listOf(request(), newer)).find(item, 2) shouldBe grantedAt + 5.minutes
            RequestGrants(listOf(request(), newer.copy(appliedAt = null))).find(item, 2) shouldBe grantedAt
            RequestGrants(listOf(request(), newer.copy(grantedAt = null))).find(item, 2) shouldBe grantedAt
            val other = createWantedVersion(MetadataId("show"), LibraryId("other"), index = 2)
            RequestGrants(listOf(request().copy(versionId = other.id))).find(item, 2).shouldBeNull()
        }

        test("what a person turns off afterwards isn't downloaded") {
            fun find(choices: StoredChoices) = RequestGrants(listOf(request()), choices).find(item, 2)
            find(StoredChoices(seasons = listOf(season(isMonitored = false, minutesLater = 1)))).shouldBeNull()
            find(StoredChoices(episodes = listOf(episode(isMonitored = false, minutesLater = 1)))).shouldBeNull()
            // It was off when somebody said yes.
            find(StoredChoices(seasons = listOf(season(isMonitored = false, minutesLater = -1)))) shouldBe grantedAt
            find(StoredChoices(seasons = listOf(season(isMonitored = false, minutesLater = 0)))) shouldBe grantedAt
            find(StoredChoices(episodes = listOf(episode(isMonitored = false, minutesLater = -1)))) shouldBe grantedAt
            find(StoredChoices(seasons = listOf(season(isMonitored = true, minutesLater = 1)))) shouldBe grantedAt
            // It came over from another program.
            find(StoredChoices(seasons = listOf(season(isMonitored = false, minutesLater = 1, userId = null)))) shouldBe grantedAt
            // The episode is on in a season that is off.
            find(
                StoredChoices(listOf(season(isMonitored = false, minutesLater = 1)), listOf(episode(isMonitored = true, minutesLater = 1))),
            ) shouldBe grantedAt
            val otherOrder = season(isMonitored = false, minutesLater = 1).copy(episodeOrder = "other")
            find(StoredChoices(seasons = listOf(otherOrder))) shouldBe grantedAt
        }
    })
