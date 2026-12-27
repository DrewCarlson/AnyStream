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
package anystream.util

import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Feature
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

class MoveFileTest :
    FunSpec({
        val disks = mapOf(
            "links" to { Jimfs.newFileSystem(Configuration.unix()) },
            "no links" to {
                Jimfs.newFileSystem(
                    Configuration
                        .unix()
                        .toBuilder()
                        .setSupportedFeatures(Feature.SYMBOLIC_LINKS)
                        .build(),
                )
            },
        )

        fun FileSystem.folder() = getPath("/movies").createDirectories()

        for ((name, create) in disks) {
            test("a file is moved, but never over another one, on a disk with $name") {
                create().use { fs ->
                    val source = fs.folder().resolve("new").apply { writeText("new") }
                    val target = fs.folder().resolve("movie").apply { writeText("old") }
                    shouldThrow<FileAlreadyExistsException> { moveWithoutReplacing(source, target) }
                    target.readText() shouldBe "old"
                    source.readText() shouldBe "new"
                    target.deleteExisting()
                    moveWithoutReplacing(source, target)
                    fs.folder().listDirectoryEntries().map { it.name } shouldContainExactly listOf("movie")
                    target.readText() shouldBe "new"
                    shouldThrow<NoSuchFileException> { moveWithoutReplacing(source, fs.folder().resolve("other")) }
                    target.exists() shouldBe true
                }
            }

            test("folders and links are moved themselves on a disk with $name") {
                create().use { fs ->
                    val disc = fs.folder().resolve("disc").createDirectories()
                    disc.resolve("video").writeText("video")
                    moveWithoutReplacing(disc, fs.folder().resolve("VIDEO_TS"))
                    fs.getPath("/movies/VIDEO_TS/video").readText() shouldBe "video"
                    val link = fs.folder().resolve("link").createSymbolicLinkPointingTo(fs.getPath("/movies/VIDEO_TS"))
                    moveWithoutReplacing(link, fs.folder().resolve("moved"))
                    fs.getPath("/movies/moved").isSymbolicLink() shouldBe true
                    fs.getPath("/movies/VIDEO_TS").isDirectory() shouldBe true
                }
            }
        }

        test("a move that was stopped in between is finished") {
            Jimfs.newFileSystem(Configuration.unix()).use { fs ->
                val source = fs.folder().resolve("new").apply { writeText("new") }
                val target = fs.folder().resolve("movie")
                Files.createLink(target, source)
                moveWithoutReplacing(source, target)
                source.exists() shouldBe false
                target.readText() shouldBe "new"
            }
        }

        for ((old, new) in listOf("Ame\u0301lie" to "Am\u00e9lie", "Stra\u00dfe" to "STRASSE", "movie" to "Movie")) {
            test("the only file isn't deleted when the disk takes $new for $old") {
                val folder = Files.createTempDirectory("move-test-")
                try {
                    val source = folder.resolve(old).apply { writeText("video") }
                    // Whether it's moved depends on the disk.
                    runCatching { moveWithoutReplacing(source, folder.resolve(new)) }
                    folder.listDirectoryEntries().single().readText() shouldBe "video"
                } finally {
                    folder.toFile().deleteRecursively()
                }
            }
        }

        test("the only file isn't deleted when its folder has a second path") {
            Jimfs.newFileSystem(Configuration.unix()).use { fs ->
                val source = fs.folder().resolve("movie").apply { writeText("video") }
                val other = fs.getPath("/other").createSymbolicLinkPointingTo(fs.folder())
                shouldThrow<FileAlreadyExistsException> { moveWithoutReplacing(source, other.resolve("movie")) }
                source.readText() shouldBe "video"
            }
        }

        test("only one of several files gets a name at the same time") {
            val folder = Files.createTempDirectory("move-test-")
            try {
                repeat(200) { round ->
                    val sources = (1..4).map { folder.resolve("$round-$it").apply { writeText("$it") } }
                    val target = folder.resolve("target-$round")
                    val start = CountDownLatch(1)
                    val moved = AtomicInteger()
                    sources
                        .map { source ->
                            thread {
                                start.await()
                                runCatching { moveWithoutReplacing(source, target) }.onSuccess { moved.incrementAndGet() }
                            }
                        }.also { start.countDown() }
                        .forEach { it.join() }
                    moved.get() shouldBe 1
                    sources.count { it.exists() } shouldBe 3
                }
            } finally {
                folder.toFile().deleteRecursively()
            }
        }
    })
