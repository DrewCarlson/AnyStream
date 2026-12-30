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
package anystream.acquisition.importing

import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.acquisition.download.ClientDownload
import anystream.acquisition.download.ClientDownloadState
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.DownloadClient
import anystream.acquisition.download.DownloadClientAbilities
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientFactory
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadClientStatus
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.DownloadFolders
import anystream.acquisition.download.DownloadRequest
import anystream.acquisition.provider.ReleaseProtocol
import anystream.db.ACQUISITION_TIME
import anystream.db.DownloadClientDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.models.AcquisitionReason
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText

private object PlainSecrets : SecretStore {
    override fun encrypt(text: String): String = text

    override fun decrypt(text: String): String = text
}

/** Only answers what the importer asks. */
private class SilentClient(
    private val type: DownloadClientType,
) : DownloadClient {
    var download: ClientDownload? = null
    var files = emptyList<ClientFile>()
    var others = emptyList<ClientDownload>()
    var filesOfOthers: List<ClientFile>? = null
    var problem: DownloadClientProblem? = null

    /** Is called with the id of the download before its files are answered. */
    var beforeFiles: (String) -> Unit = {}
    override val id = "client"
    override val name = "Client"
    override val protocol = if (type == DownloadClientType.SABNZBD) ReleaseProtocol.USENET else ReleaseProtocol.TORRENT
    override val abilities = DownloadClientAbilities().apply {
        seeds = type == DownloadClientType.QBITTORRENT
        listsFinalFiles = seeds
    }

    override suspend fun find(
        tag: String?,
        ids: Set<String>,
        infoHashes: Set<String>,
    ): List<ClientDownload> {
        problem?.let { throw DownloadClientException(it, "Not now") }
        return listOfNotNull(download?.takeIf { it.id in ids })
    }

    override suspend fun findFiles(id: String): List<ClientFile> {
        beforeFiles(id)
        return filesOfOthers?.takeIf { id != download?.id } ?: files
    }

    override suspend fun check(): DownloadClientStatus = error("Not asked")

    override suspend fun add(request: DownloadRequest): String = error("Nothing is changed")

    override suspend fun list(onlyOwn: Boolean): List<ClientDownload> {
        problem?.let { throw DownloadClientException(it, "Not now") }
        return listOfNotNull(download) + others
    }

    override suspend fun start(
        id: String,
        skippedFiles: Set<Int>,
    ) = error("Nothing is changed")

    override suspend fun pause(id: String) = error("Nothing is changed")

    override suspend fun resume(id: String) = error("Nothing is changed")

    override suspend fun remove(
        id: String,
        withFiles: Boolean,
    ) = error("Nothing is changed")
}

class ClientDownloadContentsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val acquisition = createAcquisition("a").copy(clientId = DownloadClientId("client"), clientKey = "key")

        suspend fun create(client: SilentClient): ClientDownloadContents {
            fs.getPath("/data").createDirectories()
            val isTorrent = client.abilities.seeds
            val type = if (isTorrent) DownloadClientType.QBITTORRENT else DownloadClientType.SABNZBD
            val row = DownloadClientRow(
                id = DownloadClientId("client"),
                type = type,
                protocol = type.protocol,
                name = "Client",
                isEnabled = true,
                url = "http://client.test",
                username = null,
                secret = "secret",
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
                createdAt = ACQUISITION_TIME,
            )
            DownloadClientDao(db).save(row)
            val folders = DownloadFolders(LibraryDao(db), LibraryImportDao(db), fs, CoroutineScope(Dispatchers.IO))
            val factory = DownloadClientFactory { _, _ -> client }
            return ClientDownloadContents(
                DownloadClients(
                    DownloadClientDao(db),
                    PlainSecrets,
                    KnownSecrets {
                    },
                    factory,
                    folders,
                    fs,
                ),
                DiskFileOperations(),
            )
        }

        fun complete(
            folder: String,
            isExclusive: Boolean = false,
            state: ClientDownloadState = ClientDownloadState.FINISHED,
        ) = ClientDownload("key", "Movie", state).also {
            it.folder = folder
            it.isFolderExclusive = isExclusive
        }

        test("a torrent only has the files that are wanted, on the path of the server") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            fs.getPath("/data/Movie/movie.mkv").createParentDirectories().writeText("movie")
            client.download = complete("/downloads", state = ClientDownloadState.SEEDING)
            client.files = listOf(ClientFile(0, "Movie/movie.mkv", 5), ClientFile(1, "Movie/other.mkv", 5).also { it.isWanted = false })

            val found = contents.read(acquisition).shouldBeInstanceOf<DownloadContent.Complete>()
            found.files.map { it.index } shouldContainExactly listOf(0)
            found.unwantedFiles.map { it.index } shouldContainExactly listOf(1)
            val stored = acquisition.copy(folder = found.folder)
            contents.find(stored, "Movie/movie.mkv").toString() shouldBe "/data/Movie/movie.mkv"
            contents.isRemovedAfterwards(stored) shouldBe false
        }

        test("nothing is read before the client is done, also when it checks the files again") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            client.download = complete("/downloads", state = ClientDownloadState.CHECKING)
            contents.read(acquisition) shouldBe DownloadContent.Unfinished
            client.download = complete("/downloads", state = ClientDownloadState.SEEDING)
            client.files = listOf(ClientFile(0, "movie.mkv", 5).also { it.leftBytes = 1 })
            contents.read(acquisition) shouldBe DownloadContent.Unfinished
        }

        test("a missing download needs a person, an unreachable client only time") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            contents.read(acquisition).shouldBeInstanceOf<DownloadContent.Unavailable>().reason shouldBe
                AcquisitionReason.REMOVED_IN_CLIENT
            client.problem = DownloadClientProblem.UNREACHABLE
            contents.read(acquisition) shouldBe DownloadContent.Unreachable
            client.problem = null
            client.download = complete("/elsewhere/Movie")
            client.files = listOf(ClientFile(0, "movie.mkv", 5))
            contents.read(acquisition).shouldBeInstanceOf<DownloadContent.Unavailable>().run {
                reason shouldBe AcquisitionReason.FOLDER_NOT_FOUND
                detail shouldBe "Movie"
            }
        }

        test("the folder of a news download is listed without following links") {
            val client = SilentClient(DownloadClientType.SABNZBD)
            val contents = create(client)
            val private = fs.getPath("/private/passwords.mkv").createParentDirectories().also { it.writeText("private") }
            fs.getPath("/data/Movie/Subs/en.srt").createParentDirectories().writeText("text")
            fs.getPath("/data/Movie/movie.mkv").writeText("movie")
            fs.getPath("/data/Movie/link.mkv").createSymbolicLinkPointingTo(private)
            fs.getPath("/data/Movie/linked").createSymbolicLinkPointingTo(private.parent)
            client.download = complete("/downloads/Movie", isExclusive = true)

            val found = contents.read(acquisition).shouldBeInstanceOf<DownloadContent.Complete>()
            found.files.map { it.path } shouldContainExactly listOf("Subs/en.srt", "movie.mkv")
            val stored = acquisition.copy(folder = found.folder)
            contents.isRemovedAfterwards(stored) shouldBe true
            contents.isRemovedAfterwards(stored.copy(isBorrowed = true)) shouldBe false
            contents.find(stored, "movie.mkv").toString() shouldBe "/data/Movie/movie.mkv"
            val refused = listOf("link.mkv", "linked/passwords.mkv", "../../private/passwords.mkv", "/private/passwords.mkv", "missing.mkv")
            for (path in refused) {
                contents.find(stored, path).shouldBeNull()
            }
        }

        test("a news download can be a single file in a folder with others") {
            val client = SilentClient(DownloadClientType.SABNZBD)
            val contents = create(client)
            fs.getPath("/data/movie.mkv").writeText("movie")
            fs.getPath("/data/other.mkv").writeText("other")
            client.download = complete("/downloads/movie.mkv")
            val found = contents.read(acquisition).shouldBeInstanceOf<DownloadContent.Complete>()
            found.files.map { it.path } shouldContainExactly listOf("movie.mkv")
            contents.find(acquisition.copy(folder = found.folder), "movie.mkv").toString() shouldBe "/data/movie.mkv"
            contents.find(acquisition.copy(folder = "/downloads/movie.mkv"), "movie.mkv").toString() shouldBe "/data/movie.mkv"
            contents.find(acquisition.copy(folder = "/downloads/movie.mkv"), "other.mkv").shouldBeNull()

            // Without a folder of its own, nobody knows which files belong to it.
            client.download = complete("/downloads")
            contents.read(acquisition).shouldBeInstanceOf<DownloadContent.Unavailable>().reason shouldBe AcquisitionReason.FOLDER_NOT_FOUND
        }

        test("a file that a client seeds is known, but not other files in its folder") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            val file = fs.getPath("/data/Movie/movie.mkv").createParentDirectories()
            file.writeText("movie")
            fs.getPath("/data/Movie/other.mkv").writeText("other")
            client.download = complete("/downloads", state = ClientDownloadState.SEEDING).also { it.sizeBytes = 5 }
            client.files = listOf(ClientFile(0, "Movie/movie.mkv", 5))
            contents.isShared(file) shouldBe true
            contents.isShared(fs.getPath("/data/Movie/other.mkv")) shouldBe false
            // A hard link in the library is another entry of the same file.
            fs.getPath("/library").createDirectories()
            Files.createLink(fs.getPath("/library/movie.mkv"), file)
            contents.isShared(fs.getPath("/library/movie.mkv")) shouldBe false
            client.problem = DownloadClientProblem.UNREACHABLE
            shouldThrow<DownloadClientException> { contents.isShared(file) }
        }

        test("a file can be shared when the server doesn't see the folder of the torrent") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            val file = fs.getPath("/library/movie.mkv").createParentDirectories()
            file.writeText("movie")
            // Neither a mapping nor a missing folder says anything about the file.
            for (folder in listOf("/elsewhere", "/downloads/missing")) {
                client.download = complete(folder, state = ClientDownloadState.SEEDING).also { it.sizeBytes = 5 }
                client.files = listOf(ClientFile(0, "Movie/movie.mkv", 5))
                contents.isShared(file) shouldBe true
                client.files = listOf(ClientFile(0, "Movie/movie.mkv", 5).also { it.isWanted = false })
                contents.isShared(file) shouldBe false
                client.files = listOf(ClientFile(0, "Movie/movie.mkv", 4), ClientFile(0, "Movie/other.mkv", 5))
                contents.isShared(file) shouldBe false
            }
        }

        test("a client that is turned off can still seed a file") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            db.execute("UPDATE download_client SET is_enabled = 0")
            val file = fs.getPath("/data/Movie/movie.mkv").createParentDirectories()
            file.writeText("movie")
            client.download = complete("/downloads", state = ClientDownloadState.SEEDING).also { it.sizeBytes = 5 }
            client.files = listOf(ClientFile(0, "Movie/movie.mkv", 5))
            contents.isShared(file) shouldBe true
            // It may not exist anymore.
            client.problem = DownloadClientProblem.UNREACHABLE
            contents.isShared(file) shouldBe false
        }

        test("another torrent uses the same files, whichever way its folder is written") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            fs.getPath("/data/Movie/movie.mkv").createParentDirectories().writeText("movie")
            fs.getPath("/data/linked").createSymbolicLinkPointingTo(fs.getPath("/data"))
            fs.getPath("/data/other/Movie/movie.mkv").createParentDirectories().writeText("movie")
            client.download = complete("/downloads", state = ClientDownloadState.SEEDING).also { it.sizeBytes = 5 }
            client.files = listOf(ClientFile(0, "Movie/movie.mkv", 5))
            val id = DownloadClientId("client")

            suspend fun useOf(folder: String): OtherUse {
                client.others = listOf(
                    ClientDownload("other", "Movie", ClientDownloadState.SEEDING).also {
                        it.folder = folder
                        it.sizeBytes = 5
                    },
                )
                return contents.findOtherUse(id, "key")
            }
            contents.findOtherUse(id, "key") shouldBe OtherUse.NONE
            useOf("/downloads") shouldBe OtherUse.CERTAIN
            useOf("/downloads/linked") shouldBe OtherUse.CERTAIN
            useOf("/downloads/other") shouldBe OtherUse.NONE
            // The server doesn't see it.
            useOf("/elsewhere") shouldBe OtherUse.POSSIBLE
            shouldThrow<DownloadClientException> { contents.findOtherUse(id, "gone") }.problem shouldBe DownloadClientProblem.NOT_FOUND
        }

        test("the search for other torrents ends with the first certain one, and sees those that come meanwhile") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            fs.getPath("/data/Movie/movie.mkv").createParentDirectories().writeText("movie")
            fs.getPath("/data/other/Movie/movie.mkv").createParentDirectories().writeText("movie")
            client.files = listOf(ClientFile(0, "Movie/movie.mkv", 5))
            val asked = mutableListOf<String>()

            fun other(
                id: String,
                folder: String,
            ) = ClientDownload(id, "Movie", ClientDownloadState.SEEDING).also {
                it.folder = folder
                it.sizeBytes = 5
            }

            fun reset(vararg others: ClientDownload) {
                asked.clear()
                client.download = complete("/downloads", state = ClientDownloadState.SEEDING).also { it.sizeBytes = 5 }
                client.others = others.toList()
                client.beforeFiles = { asked += it }
            }

            suspend fun use(): OtherUse = contents.findOtherUse(DownloadClientId("client"), "key")
            val (elsewhere, same) = "/downloads/other" to "/downloads"

            reset(other("1", elsewhere), other("2", same), other("3", elsewhere))
            use() shouldBe OtherUse.CERTAIN
            asked shouldBe listOf("key", "1", "2")

            // The files of each are only read once.
            reset(other("1", elsewhere), other("2", elsewhere))
            use() shouldBe OtherUse.NONE
            asked shouldBe listOf("key", "1", "2")

            // One is added, or moved to the same folder, while the last one is read.
            listOf("3", "1").forEach { late ->
                reset(other("1", elsewhere), other("2", elsewhere))
                client.beforeFiles = { id ->
                    asked += id
                    if (id == "2") client.others = client.others.filter { it.id != late } + other(late, same)
                }
                use() shouldBe OtherUse.CERTAIN
                asked shouldBe listOf("key", "1", "2", late)
            }

            // Its own files are moved.
            reset(other("1", elsewhere))
            client.beforeFiles = { id -> if (id == "1") client.download = complete("/downloads/new") }
            use() shouldBe OtherUse.POSSIBLE

            // Without the files of all others nothing is certain, except after a certain match.
            listOf(listOf(elsewhere, same) to true, listOf(same, elsewhere) to false).forEach { (folders, fails) ->
                reset(other("1", folders[0]), other("2", folders[1]))
                client.beforeFiles = {
                    val failing = if (fails) "1" else "2"
                    if (it == failing) throw DownloadClientException(DownloadClientProblem.UNREACHABLE, "Not now")
                }
                if (fails) shouldThrow<DownloadClientException> { use() } else use() shouldBe OtherUse.CERTAIN
            }
        }

        test("a file of the same name and size in another folder is only another one when the server can see that") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            val folder = fs.getPath("/data")
            client.download = complete("/downloads").also { it.sizeBytes = 5 }
            client.files = listOf(ClientFile(0, "First/movie.mkv", 5))
            client.filesOfOthers = listOf(ClientFile(0, "Second/movie.mkv", 5))
            client.others = listOf(
                ClientDownload("other", "Second", ClientDownloadState.DOWNLOADING).also {
                    it.folder = "/downloads"
                    it.sizeBytes = 5
                },
            )

            suspend fun use(): OtherUse = contents.findOtherUse(DownloadClientId("client"), "key")
            // Nothing is written yet, or the server looks into a wrong folder.
            use() shouldBe OtherUse.POSSIBLE
            val own = folder.resolve("First/movie.mkv.!qB").createParentDirectories().also { it.writeText("mo") }
            use() shouldBe OtherUse.NONE
            folder.resolve("Second/movie.mkv.!qB").createParentDirectories().writeText("mo")
            use() shouldBe OtherUse.NONE
            own.deleteExisting()
            use() shouldBe OtherUse.NONE
            own.parent.deleteExisting()
            own.parent.createSymbolicLinkPointingTo(folder.resolve("Second"))
            use() shouldBe OtherUse.CERTAIN
            // Its list of files isn't there yet, so any other one could have them.
            client.files = emptyList()
            use() shouldBe OtherUse.POSSIBLE
            val others = client.others
            client.others = emptyList()
            use() shouldBe OtherUse.NONE
            client.others = others
            client.files = listOf(ClientFile(0, "First/movie.mkv", 5))
            // One that is there says nothing about a folder that the server doesn't see.
            client.others.single().folder = "/elsewhere"
            use() shouldBe OtherUse.POSSIBLE
        }

        test("two spellings of a path can be one file for the client, although the server only sees one of them") {
            val client = SilentClient(DownloadClientType.QBITTORRENT)
            val contents = create(client)
            client.download = complete("/downloads").also { it.sizeBytes = 5 }
            client.others = listOf(
                ClientDownload("other", "Movie", ClientDownloadState.SEEDING).also {
                    it.folder = "/downloads"
                    it.sizeBytes = 5
                },
            )

            suspend fun use(
                own: String,
                other: String,
            ): OtherUse {
                client.files = listOf(ClientFile(0, own, 5))
                client.filesOfOthers = listOf(ClientFile(0, other, 5))
                return contents.findOtherUse(DownloadClientId("client"), "key")
            }
            val present = "Caf\u00e9.2020/caf\u00e9.mkv"
            fs
                .getPath("/data")
                .resolve(present)
                .createParentDirectories()
                .writeText("movie")
            for (missing in listOf("caf\u00e9.2020/caf\u00e9.mkv", "Cafe\u0301.2020/caf\u00e9.mkv", "Caf\u00e9.2020/cafe\u0301.mkv")) {
                use(present, missing) shouldBe OtherUse.POSSIBLE
                use(missing, present) shouldBe OtherUse.POSSIBLE
            }
            use(present, "Second/caf\u00e9.mkv") shouldBe OtherUse.NONE
        }
    })
