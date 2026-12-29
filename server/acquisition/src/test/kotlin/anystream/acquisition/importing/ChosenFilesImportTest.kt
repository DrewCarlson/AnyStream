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
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeBytes

private const val PACK = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"
private const val OTHER_PATH = "/tv/Dark Harbor/Season 01/old name.mkv"

private fun pathOf(number: Int) = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E0$number - Title $number.mkv"

/** What a person has decided about files counts, also when it was only a moment ago. */
class ChosenFilesImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun create() = ImportFixture(db, fs).prepare()

        suspend fun ImportFixture.addWanted(): WantedVersionRow {
            val version = addVersion("show")
            wantedItems.save(ids("e1", "e2", "e3").map { createEpisodeItem(version, it) })
            return version
        }

        suspend fun ImportFixture.addPack(
            version: WantedVersionRow,
            chosenBy: ChosenBy = ChosenBy.SERVER,
            change: (AcquisitionRow) -> AcquisitionRow = { it },
        ): AcquisitionId {
            val files = (1..3).associate { number ->
                "$PACK/Dark.Harbor.S01E0$number.1080p.WEB-DL.x264-GROUP.mkv" to createVideo(megabytes = 3.5, mark = "new $number")
            }
            return addDownload(PACK, "show", ids("e1", "e2", "e3"), files) {
                change(it.copy(startedBy = AcquisitionStart.PLANNED_SEARCH, versionId = version.id, chosenBy = chosenBy))
            }
        }

        /** One that a better release can replace. */
        suspend fun ImportFixture.addWorse(
            version: WantedVersionRow,
            path: String = pathOf(1),
        ): MediaLink {
            val release = releaseOf(version.id, "Dark.Harbor.S01E01.720p.WEB-DL.x264-GROUP", tier = 2)
            wantedItems.update(version.id, MetadataId("e1")) { it.copy(fileState = WantedFileState.BELOW_TARGET) }
            return addPresent(path, ids("e1"), release = release)
        }

        fun ImportFixture.addUnknown(number: Int) {
            at(pathOf(number)).createParentDirectories().writeBytes(createVideo(mark = "unknown $number"))
        }

        suspend fun ImportFixture.choose(
            version: WantedVersionRow,
            file: MediaLink,
        ) = wantedItems.chooseFile(MetadataId("e1"), releases.find(file.id).shouldNotBeNull().copy(versionId = version.id))

        suspend fun ImportFixture.replace(id: AcquisitionId) {
            states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING).shouldNotBeNull()
            run(id, replacesFile = true) shouldBe ImportProgress.FINISHED
        }

        /** What is in the library, without the recycle bin. */
        fun ImportFixture.imported(): List<String> = filesIn("/tv").map { markOf(it) }.sorted()

        suspend fun ImportFixture.recycledMarks(): List<String> = recycledFiles().map { markOf(it.path) }.sorted()

        context("a file that somebody added and that a person has agreed to replace") {
            val path = "/movies/River/my recording.mkv"
            val failures = mapOf<String, ImportFixture.() -> Unit>(
                "a full disk" to { operations.isFullWhileCopying = true },
                "a damaged copy" to { operations.damagedCopies = 100 },
                "a disk without write access" to { operations.isReadOnly = true },
                "a new file that can't be played" to { library.analyzedState = LifecycleState.FAILED },
            )

            suspend fun ImportFixture.addChosen(
                vararg agreed: MediaLink,
                video: ByteArray = createVideo(mark = "new"),
            ): AcquisitionId =
                addMovieDownload(video) { it.copy(chosenBy = ChosenBy.PERSON, presentFiles = agreed.map { file -> file.asPresent() }) }

            test("goes to the recycle bin, and another one stays") {
                with(create()) {
                    val old = addPresent(path, ids("movie"))
                    addPresent("/movies/River/other.mkv", ids("movie"), createVideo(megabytes = 1.0, mark = "other"))
                    run(addChosen(old)) shouldBe ImportProgress.FINISHED
                    filesIn("/movies").map { markOf(it) }.sorted() shouldBe listOf("new", "other")
                    recycledMarks() shouldBe listOf("old")
                }
            }

            test("stays when it has come after the choice") {
                with(create()) {
                    addPresent(path, ids("movie"))
                    run(addChosen()) shouldBe ImportProgress.FINISHED
                    filesIn("/movies").map { markOf(it) } shouldContain "old"
                    recycledFiles().shouldBeEmpty()
                }
            }

            test("stays when the new one is broken") {
                with(create()) {
                    val old = addPresent(path, ids("movie"))
                    run(addChosen(old, video = ByteArray(1_500_000)))
                    filesIn("/movies").map { markOf(it) } shouldContainExactly listOf("old")
                    recycledFiles().shouldBeEmpty()
                }
            }

            for ((name, fail) in failures) {
                test("stays after $name") {
                    with(create()) {
                        val old = addPresent(path, ids("movie"))
                        operations.canLink = false
                        fail()
                        run(addChosen(old))
                        filesIn("/movies").map { markOf(it) } shouldContain "old"
                        links.findById(old.id).shouldNotBeNull()
                        recycledFiles().shouldBeEmpty()
                    }
                }
            }
        }

        for (isKept in listOf(true, false)) {
            val name = if (isKept) "one that a person keeps" else "one that nobody has imported"
            test("replacing the file in the way leaves $name, and doesn't bring back a deleted episode") {
                with(create()) {
                    val version = addWanted()
                    if (isKept) {
                        addWorse(version)
                        wantedItems.update(version.id, MetadataId("e1")) { it.copy(keepsFile = true) }
                    } else {
                        addPresent(pathOf(1), ids("e1"))
                    }
                    addUnknown(2)
                    wantedItems.update(version.id, MetadataId("e3")) { it.copy(fileState = WantedFileState.GONE) }
                    val id = addPack(version)
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).run { reason to reasonDetail } shouldBe
                        (AcquisitionReason.FILE_EXISTS to "Dark Harbor - S01E02 - Title 2.mkv")
                    imported() shouldContainExactly listOf("old", "unknown 2")

                    replace(id)
                    row(id).state shouldBe AcquisitionState.SEEDING
                    imported() shouldContainExactly listOf("new 2", "old")
                    recycledMarks() shouldContainExactly listOf("unknown 2")
                }
            }
        }

        test("all files in the way are named before somebody replaces them") {
            with(create()) {
                val version = addWanted()
                addUnknown(1)
                addUnknown(3)
                val id = addPack(version)
                run(id) shouldBe ImportProgress.FINISHED
                row(id).reasonDetail shouldBe "Dark Harbor - S01E01 - Title 1.mkv, Dark Harbor - S01E03 - Title 3.mkv"
                imported() shouldContainExactly listOf("new 2", "unknown 1", "unknown 3")
                replace(id)
                imported() shouldContainExactly listOf("new 1", "new 2", "new 3")
                recycledMarks() shouldContainExactly listOf("unknown 1", "unknown 3")
            }
        }

        for (path in listOf(pathOf(1), OTHER_PATH)) {
            test("a file that is chosen while the new one is copied stays at $path") {
                with(create()) {
                    val version = addWanted()
                    val old = addWorse(version, path)
                    operations.canLink = false
                    var isChosen = false
                    operations.onChange = {
                        if (!isChosen) choose(version, old).shouldBeEmpty()
                        isChosen = true
                    }
                    val id = addPack(version)
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    imported() shouldContainExactly listOf("new 2", "new 3", "old")
                    recycledFiles().shouldBeEmpty()
                    releases.find(old.id).shouldNotBeNull().versionId shouldBe version.id
                }
            }
        }

        for (chosenBy in ChosenBy.entries) {
            test("a file that is chosen while the new one is analyzed stays next to it, for $chosenBy") {
                with(create()) {
                    val version = addWanted()
                    val old = addWorse(version, OTHER_PATH)
                    library.analyzedState = LifecycleState.MATCHED
                    val id = addPack(version, chosenBy) {
                        if (chosenBy ==
                            ChosenBy.PERSON
                        ) {
                            it.copy(startedBy = AcquisitionStart.USER, presentFiles = listOf(old.asPresent()))
                        } else {
                            it
                        }
                    }
                    downloads.run(id) shouldBe ImportProgress.ANALYZING
                    choose(version, old).shouldBeEmpty()
                    links.all().forEach { links.setLifecycleState(it.id, LifecycleState.READY) }
                    run(id) shouldBe ImportProgress.FINISHED
                    imported() shouldContainExactly listOf("new 1", "new 2", "new 3", "old")
                    recycledFiles().shouldBeEmpty()
                }
            }
        }

        test("a person is asked again about a file that was chosen after its replacement") {
            with(create()) {
                val version = addWanted()
                val old = addWorse(version)
                operations.canLink = false
                var isChosen = false
                operations.onChange = {
                    if (!isChosen) choose(version, old).shouldBeEmpty()
                    isChosen = true
                }
                val id = addPack(version, ChosenBy.PERSON) {
                    it.copy(startedBy = AcquisitionStart.USER, presentFiles = listOf(old.asPresent()))
                }
                run(id) shouldBe ImportProgress.FINISHED
                row(id).run { state to reason } shouldBe (AcquisitionState.NEEDS_ATTENTION to AcquisitionReason.FILE_EXISTS)
                imported() shouldContainExactly listOf("new 2", "new 3", "old")
                replace(id)
                imported() shouldContainExactly listOf("new 1", "new 2", "new 3")
                recycledMarks() shouldContainExactly listOf("old")
            }
        }

        for (path in listOf(pathOf(1), OTHER_PATH)) {
            test("the file of an episode with another number by now stays, and so does the download, at $path") {
                with(create()) {
                    contents.isRemoved = true
                    val version = addWanted()
                    addWorse(version, path)
                    val id = addPack(version) { it.fromUsenet() }
                    wantedItems.update(version.id, MetadataId("e1")) { it.copy(suggestsBecause = SuggestReason.RENUMBERED) }
                    run(id) shouldBe ImportProgress.FINISHED
                    imported() shouldContainExactly listOf("new 2", "new 3", "old")
                    recycledFiles().shouldBeEmpty()
                    row(id).run { state to clientRemoval } shouldBe (AcquisitionState.FINISHED to null)
                }
            }
        }

        test("an episode that gets another number while it's copied keeps its file") {
            with(create()) {
                val version = addWanted()
                addWorse(version)
                operations.canLink = false
                operations.onChange = {
                    wantedItems.update(version.id, MetadataId("e1")) { it.copy(suggestsBecause = SuggestReason.RENUMBERED) }
                }
                run(addPack(version)) shouldBe ImportProgress.FINISHED
                imported() shouldContainExactly listOf("new 2", "new 3", "old")
                recycledFiles().shouldBeEmpty()
            }
        }
    })
