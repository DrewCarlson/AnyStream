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
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.CopyStep
import anystream.models.ImportStep
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.fileSize
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.random.Random

private const val SIZE = 1_500_000L

class CopyComparisonTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun setUp(): ImportFixture = ImportFixture(db, fs).prepare().also { it.operations.canLink = false }

        test("a copy is compared before the old file goes away") {
            setUp().run {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                val copying = mutableListOf<CopyActivity.Copying?>()
                operations.afterCopy = { copying += copies.find(id) }
                operations.beforeCompare = {
                    markOf(MOVIE_PATH) shouldBe "old"
                    copying += copies.find(id)
                }
                run(id) shouldBe ImportProgress.FINISHED
                operations.compared shouldHaveSize 1
                markOf(MOVIE_PATH) shouldBe "new"
                copying.map { it?.step } shouldContainExactly listOf(CopyStep.COPYING, CopyStep.COMPARING)
                copying.map { it?.progress } shouldContainExactly listOf(0.5f, 0.5f)
                // Nothing is copied anymore.
                copies.find(id).shouldBeNull()
            }
        }

        test("a link has nothing to compare") {
            setUp().run {
                operations.canLink = true
                run(addMovieDownload())
                operations.compared.shouldBeEmpty()
            }
        }

        test("a copy that differs is made again") {
            setUp().run {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                operations.damagedCopies = 1
                run(id) shouldBe ImportProgress.FINISHED
                row(id).state shouldBe AcquisitionState.SEEDING
                operations.compared shouldHaveSize 2
                at(MOVIE_PATH).readBytes() shouldBe at(downloaded(id).single()).readBytes()
                markOf(recycledFiles().single().path) shouldBe "old"
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
            }
        }

        for (isUsenet in listOf(false, true)) {
            for (hasOld in listOf(false, true)) {
                val name = if (isUsenet) "a moved Usenet file" else "a copied torrent"
                test("$name that differs twice needs a person, ${if (hasOld) "with an old file" else "at a free path"}") {
                    setUp().run {
                        if (hasOld) addReplaceable(MOVIE_PATH, ids("movie"))
                        contents.isRemoved = isUsenet
                        val id = addMovieDownload { if (isUsenet) it.fromUsenet() else it }
                        operations.damagedCopies = 2
                        run(id) shouldBe ImportProgress.FINISHED
                        row(id).run {
                            state shouldBe AcquisitionState.NEEDS_ATTENTION
                            reason shouldBe AcquisitionReason.COPY_DIFFERS
                            clientRemoval.shouldBeNull()
                        }
                        file(id).step shouldBe ImportStep.PLANNED
                        downloaded(id) shouldHaveSize 1
                        recycledFiles().shouldBeEmpty()
                        marksIn("/movies") shouldContainExactly if (hasOld) listOf("old") else emptyList()
                        operations.compared shouldHaveSize 2

                        // Once the disk is fine again.
                        states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING)
                        run(id) shouldBe ImportProgress.FINISHED
                        markOf(MOVIE_PATH) shouldBe "new"
                        downloaded(id) shouldHaveSize if (isUsenet) 0 else 1
                    }
                }
            }
        }

        for (hasOld in listOf(false, true)) {
            test("a whole copy is only compared after a restart, ${if (hasOld) "with an old file" else "at a free path"}") {
                setUp().run {
                    if (hasOld) addReplaceable(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload()
                    operations.beforeCompare = { throw Crash() }
                    runCatching { run(id) }.exceptionOrNull().shouldBeInstanceOf<Crash>()
                    operations.beforeCompare = {}
                    operations.copyCount shouldBe 1

                    recover(id) shouldBe ImportProgress.FINISHED
                    operations.copyCount shouldBe 1
                    operations.compared shouldHaveSize 2
                    marksIn("/movies").sorted() shouldContainExactly if (hasOld) listOf("new", "old") else listOf("new")
                    markOf(MOVIE_PATH) shouldBe "new"
                }
            }
        }

        test("a copy that a crash has damaged is made again") {
            setUp().run {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                operations.beforeCompare = { throw Crash() }
                runCatching { run(id) }
                operations.beforeCompare = {}
                val temporary = operations.compared.single()
                temporary.fileSize() shouldBe SIZE
                temporary.writeBytes(ByteArray(SIZE.toInt()))

                recover(id) shouldBe ImportProgress.FINISHED
                operations.copyCount shouldBe 2
                at(MOVIE_PATH).readBytes() shouldBe at(downloaded(id).single()).readBytes()
            }
        }

        test("a copy whose download is gone can't be compared") {
            setUp().run {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                operations.beforeCompare = { throw Crash() }
                runCatching { run(id) }
                operations.beforeCompare = {}
                at(downloaded(id).single()).deleteExisting()

                recover(id)
                row(id).reason shouldBe AcquisitionReason.FOLDER_NOT_FOUND
                marksIn("/movies") shouldContainExactly listOf("old")
            }
        }

        test("nobody waits for a comparison when the download is removed") {
            setUp().run {
                addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                operations.beforeCompare = { throw Crash() }
                runCatching { run(id) }
                operations.beforeCompare = {}
                restart()
                downloads.finishStarted(id, isAbandoned = true)
                operations.compared shouldHaveSize 1
                marksIn("/movies") shouldContainExactly listOf("old")
                file(id).step shouldBe ImportStep.PLANNED
                downloaded(id) shouldHaveSize 1
            }
        }

        for (stopsAt in CopyStep.entries) {
            test("stops while ${stopsAt.name}") {
                setUp().run {
                    addReplaceable(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload()
                    downloads.run(id) { copies.find(id)?.step == stopsAt }
                    marksIn("/movies") shouldContainExactly listOf("old")
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                    file(id).step shouldBe ImportStep.PLANNED
                    downloaded(id) shouldHaveSize 1
                    copies.find(id).shouldBeNull()
                }
            }
        }

        test("subtitles are compared too, and are missed when they differ") {
            setUp().run {
                operations.canLink = true
                operations.damagedCopies = 2
                val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                val files = mapOf("$name.mkv" to createVideo(mark = "new"), "$name.en.srt" to "text".encodeToByteArray())
                val id = addDownload(name, "movie", ids("movie"), files)
                run(id) shouldBe ImportProgress.FINISHED
                row(id).state shouldBe AcquisitionState.SEEDING
                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                file(id, 1).problem shouldBe AcquisitionReason.COPY_DIFFERS
                removals.check(row(id)).shouldBeInstanceOf<RemovalCheck.Result.Kept>().reason shouldBe
                    AcquisitionKeptReason.PARTLY_IMPORTED
            }
        }

        test("the progress counts all videos") {
            setUp().run {
                val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                val progress = mutableListOf<Float>()
                operations.beforeCompare = { progress += copies.find(id).shouldNotBeNull().progress }
                run(id)
                progress shouldContainExactly listOf(0.25f, 0.75f)
            }
        }

        context("on a real disk") {
            val operations = DiskFileOperations()
            val folder = createTempDirectory("anystream-compare")
            afterSpec { folder.toFile().deleteRecursively() }

            test("files of every size are the same as their copies") {
                for (size in listOf(0, 1, 4096, 4 * 1024 * 1024, 4 * 1024 * 1024 + 1, 9_000_001)) {
                    withClue("$size bytes") {
                        val source = folder.resolve("source-$size").also { it.writeBytes(Random(size).nextBytes(size)) }
                        val copy = folder.resolve("copy-$size")
                        var copied = 0L
                        var compared = 0L
                        operations.copy(source, copy) { copied += it }
                        operations.hasSameContent(source, copy) { compared += it } shouldBe true
                        copied shouldBe size
                        compared shouldBe size
                        copy.readBytes().contentEquals(source.readBytes()) shouldBe true
                    }
                }
            }

            test("a single other byte is found, wherever it is") {
                val size = 9_000_001
                val source = folder.resolve("source").also { it.writeBytes(Random(1).nextBytes(size)) }
                for (position in listOf(0, 4 * 1024 * 1024 - 1, 4 * 1024 * 1024, size - 1)) {
                    withClue("At $position") {
                        val copy = folder.resolve("copy-at-$position")
                        copy.writeBytes(source.readBytes().also { it[position]++ })
                        operations.hasSameContent(source, copy) shouldBe false
                    }
                }
                val shorter = folder.resolve("shorter").also { it.writeBytes(source.readBytes().copyOf(size - 1)) }
                operations.hasSameContent(source, shorter) shouldBe false
            }
        }
    })
