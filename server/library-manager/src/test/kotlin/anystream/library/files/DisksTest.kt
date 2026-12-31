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
package anystream.library.files

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.nio.file.FileStore
import java.nio.file.Path

private const val TB = 1_000_000_000_000L

class DisksTest :
    FunSpec({
        fun store(
            folder: String,
            name: String,
            type: String,
            total: Long,
            free: Long,
        ): Pair<Path, FileStore> =
            Path.of(folder) to mockk<FileStore> {
                every { name() } returns name
                every { type() } returns type
                every { totalSpace } returns total
                every { usableSpace } returns free
            }

        test("folders of a disk that are mounted one by one count once") {
            val disks = groupByDisk(
                listOf(
                    store("/movies", "/dev/sda1", "ext4", 4 * TB, TB),
                    store("/shows", "/dev/sda1", "ext4", 4 * TB, TB),
                    store("/data", "/dev/nvme0n1p2", "ext4", TB, TB / 2),
                ),
            )
            disks.map { disk -> disk.folders.map { "$it" } } shouldContainExactly listOf(listOf("/movies", "/shows"), listOf("/data"))
            disks.map { it.totalBytes to it.freeBytes } shouldContainExactly listOf(4 * TB to TB, TB to TB / 2)
        }

        test("the file systems of a pool share what is free, and each has its own files") {
            val disk = groupByDisk(
                listOf(
                    store("/movies", "tank/media/movies", "zfs", 6 * TB, 2 * TB),
                    store("/shows", "tank/media/shows", "zfs", 5 * TB, 2 * TB),
                    store("/more-shows", "tank/media/shows", "zfs", 5 * TB, 2 * TB),
                ),
            ).single()
            disk.freeBytes shouldBe 2 * TB
            disk.totalBytes shouldBe 9 * TB
        }

        test("a limit for a part of a pool doesn't count for the whole pool") {
            val disk = groupByDisk(
                listOf(
                    store("/movies", "tank/movies", "zfs", 2 * TB, TB / 10),
                    store("/shows", "tank/shows", "zfs", 25 * TB, 20 * TB),
                ),
            ).single()
            disk.freeBytes shouldBe 20 * TB
            disk.totalBytes shouldBe 20 * TB + (2 * TB - TB / 10) + 5 * TB
        }

        test("shared folders of one disk are found by what is free") {
            val shares = listOf(
                store("/movies", "nas:/export/movies", "nfs4", 8 * TB, 3 * TB),
                store("/shows", "nas:/export/shows", "nfs4", 8 * TB, 3 * TB - 4096),
                store("/music", "nas:/other/music", "nfs4", 8 * TB, TB),
            )
            groupByDisk(shares).map { it.freeBytes to it.totalBytes } shouldContainExactly listOf(3 * TB to 8 * TB, TB to 8 * TB)
        }

        test("a container without a folder for its data uses the disk below it") {
            val stores = listOf(store("/movies", "/dev/sda1", "ext4", 4 * TB, TB), store("/data", "overlay", "overlay", 4 * TB, TB))
            groupByDisk(stores).single().totalBytes shouldBe 4 * TB
        }

        test("shares on Windows are compared as well, but not its own disks") {
            fun windows(
                root: String,
                name: String,
            ): Pair<Path, FileStore> {
                val rootPath = mockk<Path>()
                every { rootPath.toString() } returns root
                val folder = mockk<Path>()
                every { folder.toAbsolutePath() } returns folder
                every { folder.root } returns rootPath
                return folder to store("/", name, "NTFS", 8 * TB, 5 * TB).second
            }
            groupByDisk(listOf(windows("""\\nas\movies\""", "Movies"), windows("""\\nas\shows\""", "Shows"))) shouldHaveSize 1
            groupByDisk(listOf(windows("""D:\""", "Movies"), windows("""E:\""", "Shows"))) shouldHaveSize 2
        }

        test("different disks stay different, also when they are alike or full") {
            groupByDisk(
                listOf(store("/a", "/dev/sda1", "ext4", 4 * TB, TB), store("/b", "/dev/sdb1", "ext4", 4 * TB, TB)),
            ) shouldHaveSize 2
            groupByDisk(
                listOf(store("/a", "nas:/a", "nfs", 4 * TB, 0), store("/b", "other:/b", "nfs", 2 * TB, 0)),
            ) shouldHaveSize 2
        }

        test("a disk that can't be read is left out") {
            val broken = Path.of("/gone") to mockk<FileStore> {
                every { name() } returns "/dev/sdc1"
                every { type() } returns "ext4"
                every { totalSpace } throws IOException()
            }
            groupByDisk(listOf(broken, store("/a", "/dev/sda1", "ext4", TB, TB / 2))).single().folders shouldBe listOf(Path.of("/a"))
        }
    })
