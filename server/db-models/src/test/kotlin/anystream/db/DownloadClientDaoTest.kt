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

import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class DownloadClientDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val start = Instant.parse("2026-12-27T10:00:00Z")

        fun client(
            index: Int,
            type: DownloadClientType,
            isEnabled: Boolean = true,
        ) = DownloadClientRow(
            id = DownloadClientId("client$index"),
            type = type,
            protocol = type.protocol,
            name = "Client $index",
            isEnabled = isEnabled,
            url = "http://localhost:$index",
            username = "user",
            secret = "encrypted",
            category = "anystream",
            folder = "/downloads",
            pathMappings = """[{"client":"/downloads","server":"/data"}]""",
            ratioGoal = 1.5,
            seedMinutesGoal = null,
            seeds = true,
            seedsPrivate = true,
            metadataLimitMinutes = 30.0,
            startLimitMinutes = 360.0,
            stalledLimitMinutes = 1440.0,
            removesFinished = true,
            createdAt = start + index.minutes,
        )

        test("a client is added, replaced and removed") {
            val dao = DownloadClientDao(db)
            val client = client(1, DownloadClientType.QBITTORRENT)
            dao.save(client)
            dao.find(client.id) shouldBe client

            val changed = client.copy(username = null, secret = "other", folder = null, isEnabled = false, ratioGoal = null)
            dao.save(changed)
            dao.findAll() shouldBe listOf(changed)

            dao.delete(client.id) shouldBe true
            dao.delete(client.id) shouldBe false
            dao.findAll().shouldBeEmpty()
        }

        test("limits can be parts of a minute, and those from before are read as they were") {
            val dao = DownloadClientDao(db)
            val client = client(1, DownloadClientType.QBITTORRENT).copy(metadataLimitMinutes = 0.5, startLimitMinutes = 45 / 60.0)
            dao.save(client)
            dao.find(client.id) shouldBe client
            db.execute("UPDATE download_client SET metadata_limit_minutes = 30, stalled_limit_minutes = 7")
            dao.find(client.id) shouldBe client.copy(metadataLimitMinutes = 30.0, stalledLimitMinutes = 7.0)
        }

        test("one client is enabled for each protocol") {
            val dao = DownloadClientDao(db)
            val first = client(1, DownloadClientType.QBITTORRENT)
            val second = client(2, DownloadClientType.QBITTORRENT)
            val usenet = client(3, DownloadClientType.SABNZBD)
            dao.save(first)
            dao.save(usenet)
            dao.save(second)

            dao.findEnabled(DownloadProtocol.TORRENT) shouldBe second
            dao.findEnabled(DownloadProtocol.USENET) shouldBe usenet
            dao.findAll().filter { it.isEnabled }.map { it.id } shouldContainExactly listOf(second.id, usenet.id)

            dao.save(first)
            dao.findEnabled(DownloadProtocol.TORRENT) shouldBe first
            dao.find(second.id)?.isEnabled shouldBe false
        }

        test("a disabled client doesn't turn off the others") {
            val dao = DownloadClientDao(db)
            val first = client(1, DownloadClientType.QBITTORRENT)
            dao.save(first)
            dao.save(client(2, DownloadClientType.QBITTORRENT, isEnabled = false))
            dao.findEnabled(DownloadProtocol.TORRENT) shouldBe first
            dao.findEnabled(DownloadProtocol.USENET).shouldBeNull()
        }
    })
