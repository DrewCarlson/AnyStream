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

import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.ReleaseProviderStatusRow
import anystream.models.RequestPurpose
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours

class ReleaseProviderDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME
        val id = ReleaseProviderId("site")

        test("settings are added and replaced") {
            val dao = ReleaseProviderDao(db)
            val provider = ReleaseProviderRow(
                id = id,
                isEnabled = true,
                address = "https://site.test",
                secret = "encrypted",
                priority = 10,
                minimumSeeders = 3,
                ratioGoal = 1.5,
                seedMinutesGoal = 60,
                needsBothGoals = true,
                packNeedsBothGoals = false,
                multiLanguages = """["deu"]""",
                searchLimit = 100,
            )
            dao.save(provider)
            dao.find(id) shouldBe provider
            val changed = provider.copy(isEnabled = false, address = null, secret = null, ratioGoal = null, searchLimit = null)
            dao.save(changed)
            dao.findAll() shouldBe listOf(changed)
            dao.find(ReleaseProviderId("other")).shouldBeNull()
        }

        test("the status is replaced and removed") {
            val dao = ReleaseProviderDao(db)
            val status = ReleaseProviderStatusRow(
                providerId = id,
                problem = ProviderProblem.LIMIT_REACHED,
                failedAt = now,
                failingAt = now - 1.hours,
                failureLevel = 2,
                retryAt = now + 1.hours,
            )
            dao.saveStatus(status)
            dao.findStatus(id) shouldBe status
            val working = status.copy(problem = null, failingAt = null, retryAt = null, succeededAt = now, failureLevel = 1)
            dao.saveStatus(working)
            dao.findStatuses() shouldBe listOf(working)
            dao.deleteStatus(id)
            dao.findStatus(id).shouldBeNull()
        }

        test("requests are counted for their time and kind") {
            val dao = ReleaseProviderDao(db)
            dao.addRequest(id, isDownload = false, now - 24.hours)
            dao.addRequest(id, isDownload = false, now - 2.hours)
            dao.addRequest(id, isDownload = true, now)
            dao.addRequest(ReleaseProviderId("other"), isDownload = false, now)
            dao.countRequests(id, isDownload = false, since = now - 24.hours) shouldBe 1
            dao.countRequests(id, isDownload = false, since = now - 25.hours) shouldBe 2
            dao.countRequests(id, isDownload = true, since = now - 24.hours) shouldBe 1
            dao.findRequestTime(id, isDownload = false, since = now - 25.hours, position = 1) shouldBe now - 2.hours
            dao.findRequestTime(id, isDownload = false, since = now - 25.hours, position = 2) shouldBe now - 24.hours
            dao.findRequestTime(id, isDownload = false, since = now - 24.hours, position = 2).shouldBeNull()
            dao.addRequest(id, isDownload = false, now - 1.hours, RequestPurpose.FEED)
            val day = now - 24.hours
            dao.findRequestTime(id, isDownload = false, since = day, position = 1, setOf(RequestPurpose.FEED)) shouldBe now - 1.hours
            dao.findRequestTime(id, isDownload = false, since = day, position = 1, setOf(RequestPurpose.PLANNED)).shouldBeNull()
            dao.findRequestTime(id, isDownload = false, since = day, position = 2) shouldBe now - 2.hours
            dao.deleteRequests(before = now - 24.hours)
            dao.countRequests(id, isDownload = false, since = now - 25.hours) shouldBe 2
        }
    })
