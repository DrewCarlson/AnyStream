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
package anystream.acquisition.download

import anystream.acquisition.SecretStore
import anystream.db.DownloadClientDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.bindTestDatabase
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.FileTransfer
import anystream.models.MediaKind
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientWarningKind
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.nio.file.FileSystemException
import kotlin.io.path.createDirectories
import kotlin.time.Instant

private object ReversedSecrets : SecretStore {
    override fun encrypt(text: String): String = text.reversed()

    override fun decrypt(text: String): String? = text.reversed().takeIf { it != "other" }
}

private class ClosableClient(
    client: DownloadClient,
) : DownloadClient by client {
    var isClosed = false

    override fun close() {
        isClosed = true
    }
}

class DownloadClientsTest :
    FunSpec({
        val db by bindTestDatabase()

        fun row(
            type: DownloadClientType,
            index: Int = 1,
            secret: String = QBITTORRENT_PASSWORD,
        ) = DownloadClientRow(
            id = DownloadClientId("client$index"),
            type = type,
            protocol = type.protocol,
            name = "Client $index",
            isEnabled = true,
            url = "http://client.test/",
            username = "admin".takeIf { type == DownloadClientType.QBITTORRENT },
            secret = ReversedSecrets.encrypt(secret),
            category = "anystream",
            folder = null,
            pathMappings = """[{"client":"/downloads","server":"/data"}]""",
            ratioGoal = null,
            seedMinutesGoal = null,
            seeds = true,
            seedsPrivate = true,
            metadataLimitMinutes = 30.0,
            startLimitMinutes = 360.0,
            stalledLimitMinutes = 1440.0,
            removesFinished = true,
            createdAt = Instant.parse("2026-12-27T10:00:00Z"),
        )

        val scope = CoroutineScope(Dispatchers.IO)
        val hidden = mutableSetOf<String>()

        fun clients(
            factory: DownloadClientFactory,
            links: LinkTest = LinkTest(),
        ): DownloadClients {
            val fs = Jimfs.newFileSystem(Configuration.unix())
            fs.getPath("/data").createDirectories()
            fs.getPath("/media/movies").createDirectories()
            val folders = DownloadFolders(LibraryDao(db), LibraryImportDao(db), fs, scope).also { it.links = links }
            return DownloadClients(DownloadClientDao(db), ReversedSecrets, hidden::add, factory, folders, fs)
        }

        fun clients(
            engine: MockEngine,
            links: LinkTest = LinkTest(),
        ) = clients(BuiltInDownloadClients(engine), links)

        suspend fun addLibrary() {
            val dao = LibraryDao(db)
            dao.insertDefaultLibraries()
            val library = dao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            dao.insertDirectory(null, library.id, "/media/movies")
        }

        test("one client for each protocol, kept until its settings change") {
            val dao = DownloadClientDao(db)
            val torrents = row(DownloadClientType.QBITTORRENT)
            dao.save(torrents)
            dao.save(row(DownloadClientType.SABNZBD, index = 2))
            val clients = clients(FakeQBittorrent(QBittorrentVersion.V5_0).engine)

            clients.findEnabled().size shouldBe 2
            val first = clients.findEnabled(DownloadProtocol.TORRENT)!!
            first.ask { this }.shouldBeInstanceOf<QBittorrentDownloadClient>()
            first.paths.toServer("/downloads/a.mkv").toString() shouldBe "/data/a.mkv"
            clients.findEnabled(DownloadProtocol.USENET)!!.ask { this }.shouldBeInstanceOf<SabnzbdDownloadClient>()
            clients.findEnabled(DownloadProtocol.TORRENT) shouldBeSameInstanceAs first
            clients.forget(torrents.id)
            clients.findEnabled(DownloadProtocol.TORRENT) shouldNotBeSameInstanceAs first

            dao.save(torrents.copy(name = "Other"))
            clients.findEnabled(DownloadProtocol.TORRENT) shouldNotBeSameInstanceAs first

            dao.save(row(DownloadClientType.QBITTORRENT, index = 3))
            clients.findEnabled(DownloadProtocol.TORRENT)!!.settings.id shouldBe DownloadClientId("client3")
            clients.find(torrents.id)!!.settings.isEnabled shouldBe false
            dao.delete(torrents.id)
            clients.find(torrents.id).shouldBeNull()
        }

        test("a refused login stops until a check works") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            val dao = DownloadClientDao(db)
            val wrong = row(DownloadClientType.QBITTORRENT, secret = "wrong")
            dao.save(wrong)
            val clients = clients(server.engine)
            repeat(3) {
                val client = clients.findEnabled(DownloadProtocol.TORRENT)!!
                shouldThrow<DownloadClientException> { client.ask { list(onlyOwn = true) } }.problem shouldBe
                    DownloadClientProblem.LOGIN_REFUSED
            }
            server.logins shouldBe 1
            // Nobody asked for this one.
            clients.check(clients.find(wrong.id)!!).problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
            server.logins shouldBe 1
            clients.test(wrong).problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
            server.logins shouldBe 2

            dao.save(row(DownloadClientType.QBITTORRENT))
            clients.findEnabled(DownloadProtocol.TORRENT)!!.ask { list(onlyOwn = true) }.shouldBeEmpty()
        }

        test("clients that aren't needed anymore are closed") {
            val created = mutableListOf<ClosableClient>()
            val factory = DownloadClientFactory { type, config ->
                ClosableClient(
                    BuiltInDownloadClients(FakeQBittorrent(QBittorrentVersion.V5_2).engine).create(type, config),
                ).also(created::add)
            }
            val dao = DownloadClientDao(db)
            val clients = clients(factory)
            clients.test(row(DownloadClientType.QBITTORRENT)).isWorking shouldBe true
            created.map { it.isClosed } shouldContainExactly listOf(true)

            dao.save(row(DownloadClientType.QBITTORRENT))
            clients.findEnabled().size shouldBe 1
            clients.test(row(DownloadClientType.QBITTORRENT)).isWorking shouldBe true
            created.map { it.isClosed } shouldContainExactly listOf(true, false)

            dao.save(row(DownloadClientType.QBITTORRENT).copy(name = "Other"))
            clients.findEnabled().size shouldBe 1
            created.map { it.isClosed } shouldContainExactly listOf(true, true, false)
            clients.forget(DownloadClientId("client1"))
            created.map { it.isClosed } shouldContainExactly listOf(true, true, true)
        }

        test("a password that can't be read isn't sent") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            val unreadable = row(DownloadClientType.QBITTORRENT, secret = "other")
            clients(server.engine).test(unreadable).problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
            server.paths.shouldBeEmpty()
        }

        test("a password is known to the logs before the client is asked") {
            val clients = clients(FakeQBittorrent(QBittorrentVersion.V5_2).engine)
            hidden.clear()
            clients.readSecret(row(DownloadClientType.QBITTORRENT, secret = "first password")) shouldBe "first password"
            DownloadClientDao(db).save(row(DownloadClientType.QBITTORRENT, secret = "second password"))
            clients.findEnabled().size shouldBe 1
            hidden shouldBe setOf("first password", "second password")
        }

        test("a check finds the folders") {
            addLibrary()
            val clients = clients(FakeQBittorrent(QBittorrentVersion.V5_3).engine)
            val check = clients.test(row(DownloadClientType.QBITTORRENT))
            check.isWorking shouldBe true
            check.version shouldBe "5.3.2"
            check.folder shouldBe "/downloads/anystream"
            // qBittorrent creates it with the first download.
            check.serverFolder shouldBe "/data/anystream"
            check.warnings.shouldBeEmpty()
            check.libraryFolders.map { it.path to it.transfer } shouldContainExactly listOf("/media/movies" to FileTransfer.LINK)

            val links = LinkTest { link, _ -> throw FileSystemException("$link", null, "Invalid cross-device link") }
            val copied = clients(FakeQBittorrent(QBittorrentVersion.V5_3).engine, links).test(row(DownloadClientType.QBITTORRENT))
            copied.warnings.map { it.kind to it.path } shouldContainExactly
                listOf(DownloadClientWarningKind.CANNOT_LINK to "/media/movies")
        }

        test("a check finds wrong folders") {
            addLibrary()
            val clients = clients(FakeQBittorrent(QBittorrentVersion.V5_3).engine)
            val torrents = row(DownloadClientType.QBITTORRENT)
            val missing = clients.test(torrents.copy(folder = "/elsewhere/anystream"))
            missing.serverFolder.shouldBeNull()
            missing.warnings.map { it.kind to it.path } shouldContain
                (DownloadClientWarningKind.FOLDER_NOT_FOUND to "/elsewhere/anystream")

            val inLibrary = clients.test(torrents.copy(folder = "/media/movies/downloads"))
            inLibrary.warnings.map { it.kind to it.path } shouldContain
                (DownloadClientWarningKind.FOLDER_IN_LIBRARY to "/media/movies")
        }

        test("files of Usenet are moved") {
            addLibrary()
            val check = clients(FakeSabnzbd().engine).test(row(DownloadClientType.SABNZBD, secret = SABNZBD_KEY))
            check.isWorking shouldBe true
            // It chooses the folder, and the server can't have its parent.
            check.folder shouldBe "/downloads/complete/anystream"
            check.serverFolder.shouldBeNull()

            val server = FakeSabnzbd().apply { completeFolder = "/downloads" }
            val found = clients(server.engine).test(row(DownloadClientType.SABNZBD, secret = SABNZBD_KEY))
            found.libraryFolders.single().transfer shouldBe FileTransfer.MOVE
            found.warnings.shouldBeEmpty()
        }
    })
