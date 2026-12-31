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

import anystream.db.MediaLinkVersion
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createEpisodeItem
import anystream.db.createTestDatabase
import anystream.library.files.KnownFile
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.ImportStep
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.PresentFileVersion
import anystream.models.ReleaseOrigin
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes

private const val PATH = "/movies/Quiet River (2024)/Quiet River (2024).mkv"
private const val OTHER_PATH = "/movies/Quiet River (2024)/mine.mkv"

/** A file only goes when the server has put it there and nobody has changed it, or when a person has agreed to lose this very one. */
class ReplacedFilesImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun create() = ImportFixture(db, fs).prepare()

        suspend fun ImportFixture.addManaged(
            version: WantedVersionRow,
            path: String,
            origin: ReleaseOrigin = ReleaseOrigin.IMPORTED,
        ): MediaLink {
            wantedItems.save(listOf(createEpisodeItem(version, MetadataId("movie")).copy(fileState = WantedFileState.BELOW_TARGET)))
            val release = releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264-GROUP", tier = 2).copy(origin = origin)
            return addPresent(path, ids("movie"), release = release)
        }

        /** Somebody puts another file there. */
        suspend fun ImportFixture.exchange(
            link: MediaLink,
            isScanned: Boolean,
        ) {
            val path = fs.getPath(checkNotNull(link.filePath))
            path.writeBytes(createVideo(megabytes = 2.0, mark = "mine"))
            if (isScanned) links.replaceFile(MediaLinkVersion(link.id, path.fileSize(), path.getLastModifiedTime().toMillis()))
        }

        fun ImportFixture.present(): List<String> = filesIn("/movies").map { markOf(it) }.sorted()

        suspend fun ImportFixture.replace(
            id: AcquisitionId,
            confirmed: List<FileInPlace>,
        ) {
            states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING).shouldNotBeNull()
            repeat(20) { if (downloads.run(id, confirmed) == ImportProgress.FINISHED) return }
            error("The import never ends")
        }

        fun AcquisitionRow.startedFor(chosenBy: ChosenBy) =
            copy(
                chosenBy = chosenBy,
                startedBy = if (chosenBy == ChosenBy.PERSON) AcquisitionStart.USER else AcquisitionStart.PLANNED_SEARCH,
            )

        val byPerson = { row: AcquisitionRow -> row.copy(startedBy = AcquisitionStart.USER, chosenBy = ChosenBy.PERSON) }

        for (path in listOf(PATH, OTHER_PATH)) {
            for (chosenBy in ChosenBy.entries) {
                test("an unchanged file of the server is replaced by $chosenBy, at $path") {
                    with(create()) {
                        val version = addVersion("movie")
                        val old = addManaged(version, path)
                        val id = addMovieDownload {
                            it.startedFor(chosenBy).copy(
                                versionId = version.id,
                                presentFiles = listOf(old.asPresent(isAgreed = chosenBy == ChosenBy.PERSON)),
                            )
                        }
                        run(id) shouldBe ImportProgress.FINISHED
                        present() shouldContainExactly listOf("new")
                        recycledFiles().map { markOf(it.path) } shouldContainExactly listOf("old")
                    }
                }

                for (isScanned in listOf(true, false)) {
                    val scan = if (isScanned) "and scanned" else "but not scanned"
                    test("one that somebody has exchanged meanwhile, $scan, stays for $chosenBy, at $path") {
                        with(create()) {
                            val version = addVersion("movie")
                            val old = addManaged(version, path)
                            val id = addMovieDownload {
                                it.startedFor(chosenBy).copy(
                                    versionId = version.id,
                                    presentFiles = listOf(old.asPresent(isAgreed = chosenBy == ChosenBy.PERSON)),
                                )
                            }
                            exchange(old, isScanned)
                            run(id) shouldBe ImportProgress.FINISHED
                            present() shouldContain "mine"
                            recycledFiles().shouldBeEmpty()
                        }
                    }
                }

                test("one that is exchanged while the new one is copied stays for $chosenBy, at $path") {
                    with(create()) {
                        val version = addVersion("movie")
                        val old = addManaged(version, path)
                        operations.canLink = false
                        var isExchanged = false
                        operations.beforeCompare = {
                            if (!isExchanged) runBlocking { exchange(old, isScanned = true) }
                            isExchanged = true
                        }
                        val id = addMovieDownload {
                            it.startedFor(chosenBy).copy(
                                versionId = version.id,
                                presentFiles = listOf(old.asPresent(isAgreed = chosenBy == ChosenBy.PERSON)),
                            )
                        }
                        run(id) shouldBe ImportProgress.FINISHED
                        isExchanged shouldBe true
                        present() shouldContain "mine"
                        recycledFiles().shouldBeEmpty()
                    }
                }
            }

            for (origin in ReleaseOrigin.entries - ReleaseOrigin.IMPORTED) {
                test("the server doesn't replace a file that it only knows by $origin, at $path") {
                    with(create()) {
                        val version = addVersion("movie")
                        addManaged(version, path, origin)
                        val id = addMovieDownload { it.startedFor(ChosenBy.SERVER).copy(versionId = version.id) }
                        run(id) shouldBe ImportProgress.FINISHED
                        present() shouldContainExactly listOf("old")
                        recycledFiles().shouldBeEmpty()
                    }
                }
            }

            val notAgreed = mapOf<String, (MediaLink) -> List<PresentFileVersion>?>(
                "nothing is known about it" to { null },
                "only its id is known" to { listOf(PresentFileVersion(it.id)) },
                "the person was not asked" to { listOf(it.asPresent(isAgreed = false)) },
            )
            for ((name, files) in notAgreed) {
                test("a file of somebody else stays when $name, at $path") {
                    with(create()) {
                        val old = addPresent(path, ids("movie"))
                        val id = addMovieDownload { byPerson(it).copy(presentFiles = files(old)) }
                        run(id) shouldBe ImportProgress.FINISHED
                        present() shouldContain "old"
                        recycledFiles().shouldBeEmpty()
                        if (path == PATH) row(id).reason shouldBe AcquisitionReason.FILE_EXISTS
                    }
                }
            }
        }

        for (wasKept in listOf(false, true)) {
            test(if (wasKept) "a kept file is replaced by a person who was told that" else "a file that was chosen since then stays") {
                with(create()) {
                    val version = addVersion("movie")
                    val old = addManaged(version, OTHER_PATH)
                    wantedItems.update(version.id, MetadataId("movie")) { it.copy(keepsFile = true) }
                    val id = addMovieDownload {
                        byPerson(it).copy(versionId = version.id, presentFiles = listOf(old.asPresent(wasKept = wasKept)))
                    }
                    run(id) shouldBe ImportProgress.FINISHED
                    present() shouldContainExactly if (wasKept) listOf("new") else listOf("new", "old")
                }
            }
        }

        context("the file that a person has seen in the way") {
            suspend fun ImportFixture.addInTheWay(): AcquisitionId {
                at(PATH).createParentDirectories().writeBytes(createVideo(mark = "seen"))
                return addMovieDownload(change = byPerson).also { run(it) shouldBe ImportProgress.FINISHED }
            }

            test("is told as it is at that moment, and replaced") {
                with(create()) {
                    val id = addInTheWay()
                    val seen = targets.findInPlace(row(id))
                    seen.single().run {
                        path shouldBe at(PATH)
                        version.sizeBytes shouldBe at(PATH).fileSize()
                        otherVersion.shouldBeNull()
                    }
                    replace(id, seen)
                    present() shouldContainExactly listOf("new")
                    recycledFiles().map { markOf(it.path) } shouldContainExactly listOf("seen")
                }
            }

            for (label in listOf(null, "Small one")) {
                test("tells which version it belongs to, with the name $label") {
                    with(create()) {
                        val other = addVersion("movie") { it.copy(label = label) }
                        val version = addVersion("movie", index = 2)
                        addManaged(other, PATH)
                        val id = addMovieDownload { byPerson(it).copy(versionId = version.id) }
                        run(id)
                        row(id).reason shouldBe AcquisitionReason.FILE_EXISTS
                        targets.findInPlace(row(id)).single().otherVersion shouldBe (label ?: "720p")
                    }
                }
            }

            for (isKnown in listOf(true, false)) {
                test("isn't replaced when it was exchanged, ${if (isKnown) "and the library knows it" else "and nobody knows it"}") {
                    with(create()) {
                        val id = addInTheWay()
                        val seen = targets.findInPlace(row(id))
                        at(PATH).writeBytes(createVideo(megabytes = 2.0, mark = "mine"))
                        if (isKnown) files.register(KnownFile(at(PATH), checkNotNull(movies.libraryId), ids("movie")))
                        replace(id, seen)
                        row(id).reason shouldBe AcquisitionReason.FILE_EXISTS
                        present() shouldContainExactly listOf("mine")
                        recycledFiles().shouldBeEmpty()
                    }
                }
            }

            test("isn't replaced when it's exchanged while the new one is copied") {
                with(create()) {
                    operations.canLink = false
                    val id = addInTheWay()
                    val seen = targets.findInPlace(row(id))
                    operations.beforeCompare = { at(PATH).writeBytes(createVideo(megabytes = 2.0, mark = "mine")) }
                    replace(id, seen)
                    row(id).reason shouldBe AcquisitionReason.FILE_EXISTS
                    present() shouldContainExactly listOf("mine")
                    recycledFiles().shouldBeEmpty()
                }
            }

            test("is replaced when the library only knows an older one at its place") {
                with(create()) {
                    val old = addPresent(PATH, ids("movie"))
                    exchange(old, isScanned = false)
                    val id = addMovieDownload(change = byPerson)
                    run(id) shouldBe ImportProgress.FINISHED
                    replace(id, targets.findInPlace(row(id)))
                    present() shouldContainExactly listOf("new")
                    recycledFiles().map { markOf(it.path) } shouldContainExactly listOf("mine")
                }
            }
        }

        for (chosenBy in ChosenBy.entries) {
            for (isOther in listOf(false, true)) {
                val place = if (isOther) "another path" else "the same path"
                test("a file that was exchanged and scanned is told to people for $chosenBy, at $place") {
                    with(create()) {
                        val version = addVersion("movie")
                        val old = addManaged(version, if (isOther) OTHER_PATH else PATH)
                        val id = addMovieDownload {
                            it.startedFor(chosenBy).copy(
                                versionId = version.id,
                                presentFiles = listOf(old.asPresent(isAgreed = chosenBy == ChosenBy.PERSON)),
                            )
                        }
                        exchange(old, isScanned = true)
                        run(id) shouldBe ImportProgress.FINISHED
                        val kept = history.findOf(id, ContentAccess.All).filter { it.kind == AcquisitionEventKind.KEPT }
                        if (isOther) {
                            present() shouldContainExactly listOf("mine", "new")
                            kept.map { it.reasonDetail } shouldContainExactly listOf("mine.mkv")
                            row(id).state shouldBe AcquisitionState.SEEDING
                        } else {
                            present() shouldContainExactly listOf("mine")
                            kept.shouldBeEmpty()
                            row(id).run { state to reason } shouldBe
                                (AcquisitionState.NEEDS_ATTENTION to AcquisitionReason.FILE_EXISTS)
                        }
                        recycledFiles().shouldBeEmpty()
                    }
                }
            }
        }

        test("a file at another path that is exchanged without a scan is told to people") {
            with(create()) {
                val version = addVersion("movie")
                val old = addManaged(version, OTHER_PATH)
                val id = addMovieDownload {
                    it.startedFor(ChosenBy.SERVER).copy(versionId = version.id, presentFiles = listOf(old.asPresent(isAgreed = false)))
                }
                exchange(old, isScanned = false)
                run(id)
                history.findOf(id, ContentAccess.All).count { it.kind == AcquisitionEventKind.KEPT } shouldBe 1
                present() shouldContainExactly listOf("mine", "new")
            }
        }

        for (wasLinked in listOf(false, true)) {
            test("a file that ${if (wasLinked) "somebody has linked" else "a client has saved"} into the library isn't the server's") {
                with(create()) {
                    val version = addVersion("movie")
                    val folder = "/movies/Quiet River (2024)"
                    val id = if (wasLinked) {
                        addMovieDownload { byPerson(it).copy(versionId = version.id) }.also {
                            Files.createLink(at(PATH).createParentDirectories(), at(downloaded(it).single()))
                        }
                    } else {
                        contents.folders["download"] = folder
                        val files = mapOf("saved.mkv" to createVideo(height = 720, mark = "new"))
                        addDownload("Quiet.River.2024.720p.WEB-DL.x264-GROUP", "movie", ids("movie"), files) {
                            byPerson(it).copy(versionId = version.id, isBorrowed = true)
                        }
                    }
                    run(id) shouldBe ImportProgress.FINISHED
                    val file = links.all().single()
                    releases.find(file.id)?.origin shouldBe ReleaseOrigin.PRESENT

                    // The person has removed it from the client and kept the file.
                    contents.files.remove("download")
                    contents.folders.remove("download")
                    wantedItems.save(listOf(createEpisodeItem(version, MetadataId("movie")).copy(fileState = WantedFileState.BELOW_TARGET)))
                    val second = addMovieDownload(createVideo(height = 2160, mark = "upgrade"), id = "second") {
                        it.startedFor(ChosenBy.SERVER).copy(versionId = version.id, presentFiles = listOf(file.asPresent(isAgreed = false)))
                    }
                    run(second)
                    present() shouldContain "new"
                    recycledFiles().shouldBeEmpty()
                }
            }
        }

        for (canLink in listOf(true, false)) {
            for (hasOld in listOf(true, false)) {
                val way = "${if (canLink) "linked" else "copied"} ${if (hasOld) "over an old one" else "to a free path"}"
                test("a file of the same size that was exchanged while the server was stopped isn't the new one, $way") {
                    var exchanged = 0
                    var point = 0
                    var isCrashed = true
                    while (isCrashed) {
                        val (connection, database) = createTestDatabase()
                        connection.use {
                            Jimfs.newFileSystem(Configuration.unix()).use { disk ->
                                with(ImportFixture(database, disk).prepare()) {
                                    operations.canLink = canLink
                                    contents.isRemoved = true
                                    if (hasOld) addReplaceable(PATH, ids("movie"))
                                    val id = addMovieDownload { it.fromUsenet() }
                                    crashes.crashAt(point++)
                                    isCrashed = runCatching { run(id) }.exceptionOrNull() is Crash
                                    crashes.reset()
                                    val isNew = isCrashed && at(PATH).exists() && markOf(PATH) == "new"
                                    if (isNew) {
                                        exchanged++
                                        at(PATH).deleteExisting()
                                        at(PATH).writeBytes(createVideo(mark = "mine"))
                                        at(PATH).setLastModifiedTime(FileTime.fromMillis(1_000))
                                    }
                                    if (isCrashed) recover(id)
                                    if (isNew) {
                                        withClue("Stopped at point ${point - 1}") {
                                            markOf(PATH) shouldBe "mine"
                                            links.findByFilePath(PATH)?.takeIf { it.modifiedAt == 1_000L }?.let {
                                                releases.find(it.id)?.origin shouldNotBe ReleaseOrigin.IMPORTED
                                            }
                                            // It's still in the download, or was in the library completely before.
                                            val isDone = file(id).step == ImportStep.DONE
                                            (isDone || downloaded(id).any { markOf(it) == "new" }) shouldBe true
                                        }
                                    }
                                }
                            }
                        }
                    }
                    exchanged shouldBeGreaterThan 2
                }
            }
        }

        for (isScanned in listOf(true, false)) {
            val scan = if (isScanned) "and scanned" else "but not scanned"
            test("subtitles whose time somebody has corrected, $scan, stay when their video is replaced") {
                with(create()) {
                    val version = addVersion("movie")
                    val name = "Quiet.River.2024.720p.WEB-DL.x264-GROUP"
                    val files = mapOf(
                        "$name.mkv" to createVideo(height = 720, mark = "first"),
                        "$name.en.srt" to "00:01:02".encodeToByteArray(),
                        "$name.de.srt" to "00:01:02".encodeToByteArray(),
                    )
                    run(addDownload(name, "movie", ids("movie"), files, "first") { it.copy(versionId = version.id) })
                    val subtitles = links.all().first { it.filePath.orEmpty().endsWith(".en.srt") }
                    val file = fs.getPath(checkNotNull(subtitles.filePath))
                    file.writeBytes("00:01:07".encodeToByteArray())
                    file.setLastModifiedTime(FileTime.fromMillis(1_000))
                    if (isScanned) links.replaceFile(MediaLinkVersion(subtitles.id, file.fileSize(), 1_000))
                    wantedItems.save(
                        listOf(createEpisodeItem(version, MetadataId("movie")).copy(fileState = WantedFileState.BELOW_TARGET)),
                    )
                    run(addMovieDownload(id = "second") { it.startedFor(ChosenBy.SERVER).copy(versionId = version.id) })
                    recycledFiles().filter { it.parentId == null }.map { markOf(it.path) } shouldContainExactly listOf("first")
                    file.readText() shouldBe "00:01:07"
                    file.resolveSibling(file.fileName.toString().replace(".en.", ".de.")).exists() shouldBe false
                }
            }
        }
    })
