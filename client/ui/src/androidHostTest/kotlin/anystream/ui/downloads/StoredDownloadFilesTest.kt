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
package anystream.ui.downloads

import androidx.media3.exoplayer.scheduler.Requirements
import anystream.client.downloads.DownloadStatus.Waiting
import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StoredDownloadFilesTest {
    private val directory = Files.createTempDirectory("downloads").toFile()
    private val files = StoredDownloadFiles(directory)

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test
    fun `files are replaced as a whole and deleted with their directory`() {
        assertEquals(emptyList(), files.list("user"))
        assertNull(files.read("user/link/record.json"))
        files.write("user/link/record.json", "a long text")
        files.write("user/link/record.json", "short")
        files.write("user/progress.json", "")
        val picture = byteArrayOf(-1, 0, 1)
        files.write("user/link/previews.bif", picture)
        assertContentEquals(picture, files.readBytes("user/link/previews.bif"))
        assertNull(files.readBytes("user/link/other"))
        assertEquals(directory.resolve("user/a b"), File(URI(files.urlOf("user/a b"))))
        assertEquals("short", files.read("user/link/record.json"))
        assertEquals(setOf("record.json", "previews.bif"), files.list("user/link").toSet())
        files.delete("user/link")
        assertEquals(listOf("progress.json"), files.list("user"))
        files.delete("user/link")
    }

    @Test
    fun `the user learns what a download waits for`() {
        val cases = mapOf(
            0 to Waiting.Reason.QUEUE,
            Requirements.NETWORK to Waiting.Reason.NETWORK,
            Requirements.NETWORK_UNMETERED to Waiting.Reason.WIFI,
            Requirements.NETWORK_UNMETERED or Requirements.DEVICE_STORAGE_NOT_LOW to Waiting.Reason.SPACE,
        )
        cases.forEach { (requirements, expected) -> assertEquals(expected, findWaitingReason(requirements)) }
    }
}
