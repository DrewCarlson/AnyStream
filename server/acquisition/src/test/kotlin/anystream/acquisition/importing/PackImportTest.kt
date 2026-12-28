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

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createEpisodeItem
import anystream.db.createTestDatabase
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ImportStep
import anystream.models.MetadataId
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private const val PACK = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"

/** Named like `S01E01`, or `S01E01E02` for one with two episodes. */
private fun video(name: String): Pair<String, ByteArray> {
    val episodes = name.count { it == 'E' }
    return "$PACK/Dark.Harbor.$name.1080p.WEB-DL.x264-GROUP.mkv" to createVideo(megabytes = 3.5 * episodes, mark = "new $name")
}

private val TEXT = "text".encodeToByteArray()

/** Packs of which only some episodes are needed. */
class PackImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun ImportFixture.addWanted(): WantedVersionRow {
            val version = addVersion("show")
            wantedItems.save(ids("e1", "e2", "e3").map { createEpisodeItem(version, it) })
            return version
        }

        suspend fun create() = ImportFixture(db, fs).prepare()

        suspend fun ImportFixture.addPack(
            version: WantedVersionRow,
            items: List<MetadataId>,
            vararg files: Pair<String, ByteArray>,
            chosenBy: ChosenBy? = ChosenBy.SERVER,
            name: String = PACK,
            change: (AcquisitionRow) -> AcquisitionRow = { it },
        ): AcquisitionId =
            addDownload(name, "show", items, files.toMap()) {
                change(it.copy(startedBy = AcquisitionStart.PLANNED_SEARCH, versionId = version.id, chosenBy = chosenBy))
            }

        /** What is in the library, without the recycle bin. */
        fun ImportFixture.imported(): List<String> = filesIn("/tv").map { markOf(it) }.sorted()

        suspend fun ImportFixture.stateOf(
            id: AcquisitionId,
            episode: String,
        ): AcquisitionItemState = dao.findItems(id).single { it.metadataId == MetadataId(episode) }.state

        suspend fun ImportFixture.shouldBeKept(id: AcquisitionId) {
            row(id).run {
                state shouldBe AcquisitionState.FINISHED
                clientRemoval.shouldBeNull()
                keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
            }
        }

        for (chosenBy in listOf(ChosenBy.SERVER, ChosenBy.SEARCH_NOW)) {
            test("only needed episodes are imported, and nothing else is left in the client, for $chosenBy") {
                with(create()) {
                    contents.isRemoved = true
                    val files = arrayOf(
                        video("S01E01"),
                        video("S01E02"),
                        video("S01E03"),
                        "$PACK/Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP.en.srt" to TEXT,
                        "$PACK/Dark.Harbor.S01E02.1080p.WEB-DL.x264-GROUP.en.srt" to TEXT,
                        "$PACK/Subs/Dark.Harbor.S01E03.1080p.WEB-DL.x264-GROUP/2_English.srt" to TEXT,
                    )
                    val id = addPack(addWanted(), ids("e1"), *files, chosenBy = chosenBy) { it.fromUsenet() }
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/tv").filter { it.endsWith(".mkv") }.map { markOf(it) } shouldContainExactly listOf("new S01E01")
                    filesIn("/tv") shouldHaveSize 2
                    listOf(1, 2, 4, 5).map { file(id, it).problem }.toSet() shouldBe setOf(AcquisitionReason.NOT_NEEDED)
                    row(id).run {
                        state shouldBe AcquisitionState.FINISHED
                        clientRemoval shouldBe AcquisitionRemoval.WITH_FILES
                        keptReason.shouldBeNull()
                    }
                    removals.check(row(id)) shouldBe RemovalCheck.Result.Removable
                    // Not without the file in the library.
                    db.execute("DELETE FROM media_link")
                    (removals.check(row(id)) is RemovalCheck.Result.Kept).shouldBeTrue()
                }
            }
        }

        for (chosenBy in listOf(ChosenBy.PERSON, null)) {
            test("what a person has chosen stays when a part of it isn't imported, for $chosenBy") {
                with(create()) {
                    contents.isRemoved = true
                    val id = addPack(addWanted(), ids("e1"), video("S01E01"), video("S01E02"), chosenBy = chosenBy) { it.fromUsenet() }
                    run(id)
                    file(id, 1).problem shouldBe AcquisitionReason.WRONG_CONTENT
                    shouldBeKept(id)
                }
            }
        }

        test("a video that isn't surely another episode keeps the download") {
            for ((index, name) in listOf("recording", "Dark.Harbor.S01E09.1080p.WEB-DL.x264-GROUP").withIndex()) {
                withClue(name) {
                    val (connection, own) = createTestDatabase()
                    connection.use {
                        with(ImportFixture(own, fs, "/$index").prepare()) {
                            contents.isRemoved = true
                            val other = "$PACK/$name.mkv" to createVideo(megabytes = 3.5, mark = "other")
                            val id = addPack(addWanted(), ids("e1"), video("S01E01"), other) { it.fromUsenet() }
                            run(id)
                            imported() shouldContainExactly listOf("new S01E01")
                            (file(id, 1).problem != AcquisitionReason.NOT_NEEDED).shouldBeTrue()
                            shouldBeKept(id)
                        }
                    }
                }
            }
        }

        test("a needed episode that is broken or not there keeps the download") {
            with(create()) {
                contents.isRemoved = true
                val broken = "$PACK/Dark.Harbor.S01E02.1080p.WEB-DL.x264-GROUP.mkv" to ByteArray(3_500_000)
                val id = addPack(addWanted(), ids("e1", "e2"), video("S01E01"), broken, video("S01E03")) { it.fromUsenet() }
                run(id)
                imported() shouldContainExactly listOf("new S01E01")
                shouldBeKept(id)
            }
            val (connection, own) = createTestDatabase()
            connection.use {
                with(ImportFixture(own, fs, "/other").prepare()) {
                    contents.isRemoved = true
                    val id = addPack(addWanted(), ids("e1", "e2"), video("S01E01"), video("S01E03")) { it.fromUsenet() }
                    run(id)
                    file(id, 1).problem shouldBe AcquisitionReason.NOT_NEEDED
                    stateOf(id, "e2") shouldBe AcquisitionItemState.NOT_INCLUDED
                    shouldBeKept(id)
                }
            }
        }

        test("an episode that was deleted while its pack was loading stays away") {
            with(create()) {
                contents.isRemoved = true
                val version = addWanted()
                val files = arrayOf(video("S01E01"), video("S01E02"), video("S01E03"))
                val id = addPack(version, ids("e1", "e2", "e3"), *files) { it.fromUsenet() }
                wantedItems.update(version.id, MetadataId("e2")) { it.copy(fileState = WantedFileState.GONE) }
                // One that was turned off is still what the download was started for.
                wantedItems.update(version.id, MetadataId("e3")) { it.copy(isMonitored = false) }
                run(id) shouldBe ImportProgress.FINISHED
                imported() shouldContainExactly listOf("new S01E01", "new S01E03")
                file(id, 1).problem shouldBe AcquisitionReason.FILE_DELETED
                stateOf(id, "e2") shouldBe AcquisitionItemState.SKIPPED
                shouldBeKept(id)
            }
        }

        test("a pack whose episodes were all deleted waits for a person") {
            with(create()) {
                val version = addWanted()
                val id = addPack(version, ids("e1", "e2"), video("S01E01"), video("S01E02"))
                for (episode in ids("e1", "e2")) {
                    wantedItems.update(version.id, episode) { it.copy(fileState = WantedFileState.BELOW_TARGET) }
                }
                run(id)
                row(id).run { state to reason } shouldBe (AcquisitionState.NEEDS_ATTENTION to AcquisitionReason.FILE_DELETED)
                filesIn("/tv").shouldBeEmpty()
            }
        }

        test("a file with two episodes isn't imported when one of them was deleted or left out") {
            with(create()) {
                val version = addWanted()
                wantedItems.update(version.id, MetadataId("e2")) { it.copy(fileState = WantedFileState.GONE) }
                val both = addPack(version, ids("e1", "e2", "e3"), video("S01E01E02"), video("S01E03"))
                run(both)
                imported() shouldContainExactly listOf("new S01E03")
                file(both).problem shouldBe AcquisitionReason.FILE_DELETED
            }
            val (connection, own) = createTestDatabase()
            connection.use {
                with(ImportFixture(own, fs, "/other").prepare()) {
                    // The second one isn't part of the download.
                    val id = addPack(addWanted(), ids("e1", "e3"), video("S01E01E02"), video("S01E03"))
                    run(id)
                    imported() shouldContainExactly listOf("new S01E03")
                    file(id).run { step to problem } shouldBe (ImportStep.SKIPPED to AcquisitionReason.WRONG_CONTENT)
                }
            }
        }

        test("a file with an episode that is there and one that isn't is no reason to remove the download") {
            with(create()) {
                contents.isRemoved = true
                val version = addWanted()
                val release = releaseOf(version.id, "Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP", tier = 0)
                val path = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01.mkv"
                addPresent(path, ids("e1"), createVideo(megabytes = 3.5, mark = "old"), release)
                wantedItems.update(version.id, MetadataId("e1")) { it.copy(fileState = WantedFileState.COMPLETE, keepsFile = true) }
                val id = addPack(version, ids("e1", "e2", "e3"), video("S01E01E02"), video("S01E03")) { it.fromUsenet() }
                run(id)
                imported() shouldContainExactly listOf("new S01E03", "old")
                recycledFiles().shouldBeEmpty()
                shouldBeKept(id)
            }
        }

        test("a show without folders for its seasons stays like that") {
            with(create()) {
                val version = addWanted()
                addPresent("/tv/Dark Harbor/Dark Harbor - S01E01.mkv", ids("e1"))
                run(addPack(version, ids("e2"), video("S01E01"), video("S01E02")))
                filesIn("/tv") shouldContainExactly
                    listOf("/tv/Dark Harbor/Dark Harbor - S01E01.mkv", "/tv/Dark Harbor/Dark Harbor - S01E02 - Title 2.mkv")
            }
        }

        test("a mixed pack ends the same way wherever the server is stopped") {
            var point = 0
            var isCrashed = true
            while (isCrashed) {
                val (connection, own) = createTestDatabase()
                connection.use {
                    Jimfs.newFileSystem(Configuration.unix()).use { disk ->
                        withClue("Stopped at point $point") {
                            with(ImportFixture(own, disk).prepare()) {
                                contents.isRemoved = true
                                val version = addWanted()
                                val release = releaseOf(version.id, "Dark.Harbor.S01E01.720p.WEB-DL.x264-GROUP", tier = 2)
                                addPresent(EPISODE_PATH, ids("e1"), release = release)
                                wantedItems.update(version.id, MetadataId("e1")) { it.copy(fileState = WantedFileState.BELOW_TARGET) }
                                wantedItems.update(version.id, MetadataId("e2")) { it.copy(fileState = WantedFileState.GONE) }
                                // The first one gets better, the second one was deleted, and the third one is left out.
                                val files = arrayOf(video("S01E01"), video("S01E02"), video("S01E03"))
                                val id = addPack(version, ids("e1", "e2"), *files) { it.fromUsenet() }
                                crashes.crashAt(point)
                                isCrashed = try {
                                    run(id)
                                    false
                                } catch (_: Crash) {
                                    true
                                }
                                if (isCrashed) recover(id) shouldBe ImportProgress.FINISHED
                                filesIn("/tv") shouldContainExactly listOf(EPISODE_PATH)
                                markOf(EPISODE_PATH) shouldBe "new S01E01"
                                recycledFiles().map { markOf(it.path) } shouldContainExactly listOf("old")
                                recycled.findUnfinished().shouldBeEmpty()
                                stateOf(id, "e2") shouldBe AcquisitionItemState.SKIPPED
                                shouldBeKept(id)
                            }
                        }
                    }
                }
                point++
            }
            point shouldBeGreaterThan 4
        }
    })
