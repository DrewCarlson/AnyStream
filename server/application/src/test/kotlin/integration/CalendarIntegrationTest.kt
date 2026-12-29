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
package anystream.integration

import anystream.db.TestLibrary
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.createEpisodeItem
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.CalendarDownload
import anystream.models.api.CalendarResponse
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate

class CalendarIntegrationTest :
    FunSpec({
        test("only those who manage downloads learn about them") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val show = library.addShow("show", mapOf(1 to 2), hasFile = { _, episode -> episode == 1 }, minAge = 16)
                db.execute("UPDATE metadata SET first_available_at = '2026-01-0' || (\"index\" * 4) || 'T00:00:00Z' WHERE parent_index = 1")
                val version = createWantedVersion(show, library.libraryId(MediaKind.TV))
                WantedTitleDao(db).add(createWantedTitle(show), version)
                WantedItemDao(db).save(listOf(createEpisodeItem(version, MetadataId("show-s1e2"))))
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val child = signupInvited(admin, "child", ContentAccess(maxAge = 12))
                val downloader = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))

                suspend fun find(
                    session: String?,
                    query: String = "from=2026-01-01&to=2026-01-31",
                ) = client.get("/api/calendar?$query") { if (session != null) withSession(session) }

                suspend fun downloads(session: String) = find(session).body<CalendarResponse>().entries.map { it.download }
                downloads(admin) shouldBe listOf(null, CalendarDownload.MISSING)
                downloads(viewer) shouldBe listOf(null, null)
                downloads(child) shouldBe emptyList()
                find(downloader).status shouldBe HttpStatusCode.Forbidden
                find(null).status shouldBe HttpStatusCode.Unauthorized

                find(viewer, "from=2026-01-05&to=2026-01-07").body<CalendarResponse>() shouldBe
                    CalendarResponse(nextDate = LocalDate(2026, 1, 8), previousDate = LocalDate(2026, 1, 4))
                find(viewer, "from=2026-01-01&to=2026-01-31&kinds=movie").body<CalendarResponse>() shouldBe CalendarResponse()
                find(viewer, "from=2026-01-01&to=2026-01-31&kinds=other&scope=other").status shouldBe HttpStatusCode.OK
                find(viewer, "").status shouldBe HttpStatusCode.OK
                find(viewer, "from=2026-01-01&to=2026-03-03").status shouldBe HttpStatusCode.OK
                listOf(
                    "from=2026-01-01&to=2026-03-04",
                    "from=2026-01-02&to=2026-01-01",
                    "from=January",
                    "to=2026-02-30",
                    "from=-0001-01-01&to=-0001-01-02",
                ).forEach { withClue(it) { find(viewer, it).status shouldBe HttpStatusCode.UnprocessableEntity } }
            }
        }
    })
