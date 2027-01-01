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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.release.EpisodeNumbers
import anystream.acquisition.release.NumberedEpisode
import anystream.acquisition.release.NumberedOrder
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createAcquisitionFile
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.ImportStep
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.FileAssignment
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

private const val SEASON = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"

/** Only remembers what it was asked for. */
private class IdleImporter : Importer {
    val requests = mutableListOf<AcquisitionId>()

    override suspend fun start() = Unit

    override fun request(
        id: AcquisitionId,
        replacedFiles: List<FileInPlace>,
    ) {
        requests += id
    }

    override fun resume(id: AcquisitionId) = Unit

    override suspend fun cancel(id: AcquisitionId) = Unit
}

class AcquisitionFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val importer = IdleImporter()
        beforeTest { importer.requests.clear() }

        fun ImportFixture.createFiles() = AcquisitionFiles(dao, states, titles, contents, planner, targets, importer, fs)

        suspend fun create() = ImportFixture(db, fs).prepare()

        suspend fun ImportFixture.addUnclear(): AcquisitionId =
            addDownload(
                SEASON,
                "show",
                ids("e1", "e2"),
                mapOf("first.mkv" to createVideo(mark = "a"), "second.mkv" to createVideo(mark = "b"), "info.nfo" to ByteArray(10)),
            )

        test("files are shown before the import, and nobody else sees them") {
            with(create()) {
                val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2")) { it.copy(state = AcquisitionState.DOWNLOADING) }
                val found = createFiles().find(id, ContentAccess.All).shouldNotBeNull()
                found.files.map { it.metadataIds } shouldContainExactly listOf(ids("e1"), ids("e2"))
                found.files.all { it.canAssign } shouldBe true
                found.episodes.map { it.number to it.state } shouldContainExactly
                    listOf(1 to AcquisitionItemState.WANTED, 2 to AcquisitionItemState.WANTED, 3 to null)
                dao.findFiles(id).shouldBeEmpty()

                createFiles().find(id, ContentAccess(libraryIds = setOf(movies.libraryId))).shouldBeNull()
            }
        }

        test("the choice of a person is imported") {
            with(create()) {
                val id = addUnclear()
                run(id)
                row(id).reason shouldBe AcquisitionReason.FILES_UNCLEAR
                val files = createFiles()
                files.find(id, ContentAccess.All)!!.files.map { it.kind to it.canAssign } shouldContainExactly
                    listOf(AcquisitionFileKind.VIDEO to true, AcquisitionFileKind.VIDEO to true, AcquisitionFileKind.OTHER to false)

                val saved = files.assign(id, listOf(FileAssignment(0, ids("e2")), FileAssignment(1, ids("e3"))), ContentAccess.All)
                saved.files.take(2).map { it.isAssigned to it.metadataIds } shouldContainExactly
                    listOf(true to ids("e2"), true to ids("e3"))
                importer.requests shouldContainExactly listOf(id)
                row(id).state shouldBe AcquisitionState.IMPORTING

                run(id) shouldBe ImportProgress.FINISHED
                row(id).state shouldBe AcquisitionState.SEEDING
                markOf("/tv/Dark Harbor/Season 01/Dark Harbor - S01E02 - Title 2.mkv") shouldBe "a"
                markOf("/tv/Dark Harbor/Season 01/Dark Harbor - S01E03 - Title 3.mkv") shouldBe "b"
                files.find(id, ContentAccess.All)!!.files.first().run {
                    target shouldBe "Dark Harbor/Season 01/Dark Harbor - S01E02 - Title 2.mkv"
                    step shouldBe ImportStep.DONE
                    canAssign shouldBe false
                }
            }
        }

        test("a file can be left out") {
            with(create()) {
                val id = addUnclear()
                run(id)
                createFiles().assign(id, listOf(FileAssignment(0, ids("e1")), FileAssignment(1, emptyList())), ContentAccess.All)
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/tv") shouldContainExactly listOf(EPISODE_PATH)
                dao.findItems(id).associate { it.metadataId.value to it.state } shouldBe
                    mapOf("e1" to AcquisitionItemState.IMPORTED, "e2" to AcquisitionItemState.NOT_INCLUDED)
            }
        }

        test("a subtitle of episode 10 doesn't belong to episode 1") {
            with(create()) {
                val numbers = listOf(1, 10).map { NumberedEpisode(MetadataId("e$it"), 1, it) }
                val title = ImportTitle(
                    id = MetadataId("show"),
                    kind = MediaKind.TV,
                    title = "Show",
                    numbers = EpisodeNumbers(listOf(NumberedOrder("default", numbers))),
                )

                fun file(
                    path: String,
                    vararg episodes: String,
                ) = createAcquisitionFile(AcquisitionId("download"), index = 0, metadataIds = ids(*episodes)).copy(sourcePath = path)
                val first = file("Show S01E1.mkv", "e1")
                val tenth = file("Tenth.mkv", "e10")
                val subtitle = file("Show S01E10.en.srt")
                planner.findVideo(subtitle, title, listOf(first, tenth)) shouldBe tenth
                planner.findVideo(subtitle, title, listOf(first)).shouldBeNull()
                planner.findVideo(file("Show S01E1.en.srt"), title, listOf(first, tenth)) shouldBe first
            }
        }

        test("what can't be right is refused, and nothing is saved") {
            with(create()) {
                val id = addUnclear()
                run(id)
                val files = createFiles()

                suspend fun refuse(
                    access: ContentAccess = ContentAccess.All,
                    vararg choices: FileAssignment,
                ) = shouldThrow<AcquisitionException> { files.assign(id, choices.toList(), access) }.problem

                refuse(choices = arrayOf(FileAssignment(0, ids("movie")))) shouldBe AcquisitionProblem.EPISODES_NOT_FOUND
                refuse(choices = arrayOf(FileAssignment(9, ids("e1")))) shouldBe AcquisitionProblem.NOT_POSSIBLE_NOW
                refuse(choices = arrayOf(FileAssignment(2, ids("e1")))) shouldBe AcquisitionProblem.NOT_POSSIBLE_NOW
                refuse(choices = arrayOf(FileAssignment(0, ids("e1")), FileAssignment(1, ids("e1")))) shouldBe
                    AcquisitionProblem.NOT_POSSIBLE_NOW
                refuse(ContentAccess(libraryIds = setOf(movies.libraryId)), FileAssignment(0, ids("e1"))) shouldBe
                    AcquisitionProblem.DOWNLOAD_NOT_FOUND
                dao.findFiles(id).none { it.isAssigned } shouldBe true

                states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING)
                refuse(choices = arrayOf(FileAssignment(0, ids("e1")))) shouldBe AcquisitionProblem.NOT_POSSIBLE_NOW
            }
        }
    })
