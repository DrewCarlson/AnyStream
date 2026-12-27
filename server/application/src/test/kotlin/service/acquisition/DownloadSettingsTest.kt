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
package anystream.service.acquisition

import anystream.acquisition.SecretStore
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.DownloadFolders
import anystream.config.AnyStreamConfig
import anystream.db.DownloadClientDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.SettingsDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.DownloadClientType
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

private object ReversedSecrets : SecretStore {
    override fun encrypt(text: String): String = text.reversed()

    override fun decrypt(text: String): String = text.reversed()
}

class DownloadSettingsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val scope = CoroutineScope(Dispatchers.IO)
        val hidden = mutableSetOf<String>()

        /** A server that has just started. */
        fun settings(
            programs: FakeDownloadClients = FakeDownloadClients(),
            config: AnyStreamConfig = AnyStreamConfig(),
        ): DownloadSettings {
            hidden.clear()
            val dao = DownloadClientDao(db)
            val folders = DownloadFolders(LibraryDao(db), LibraryImportDao(db), fs, scope)
            val clients = DownloadClients(dao, ReversedSecrets, hidden::add, programs, folders, fs)
            return DownloadSettings(config, dao, SettingsDao(db), ReversedSecrets, hidden::add, clients)
        }

        fun body(
            secret: String,
            isEnabled: Boolean = true,
        ) = DownloadClientBody(
            DownloadClientSettings(DownloadClientType.QBITTORRENT, "Home", isEnabled, "http://client.test", "admin"),
            secret,
        )

        test("passwords are hidden when they are saved, tested and loaded, before any client is asked") {
            val programs = FakeDownloadClients()
            val first = settings(programs)
            first.create(body("saved password"))
            first.create(body("password of one that is off", isEnabled = false))
            hidden shouldBe setOf("saved password", "password of one that is off")
            first.check(body("tested password"))
            ("tested password" in hidden) shouldBe true
            programs.qBittorrent.configs.clear()

            settings(programs).start()
            hidden shouldBe setOf("saved password", "password of one that is off")
            programs.qBittorrent.configs.shouldBeEmpty()
        }

        test("a client of the configuration that was deleted doesn't come back") {
            val configured = AnyStreamConfig(
                qbittorrent = AnyStreamConfig.QbittorrentCredentials("http://qbittorrent.test", "admin", "right password"),
            )
            val first = settings(config = configured)
            first.start()
            first.delete(first.findAll().single().id) shouldBe true

            val second = settings(config = configured)
            second.start()
            second.findAll().shouldBeEmpty()
        }
    })
