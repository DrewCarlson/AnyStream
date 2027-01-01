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

import anystream.client.downloads.DownloadStatus.Failed
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSError
import platform.Foundation.NSFileNoSuchFileError
import platform.Foundation.NSFileWriteNoPermissionError
import platform.Foundation.NSFileWriteOutOfSpaceError
import platform.Foundation.NSFileWriteUnknownError
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.NSUnderlyingErrorKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UrlSessionTransfersTest {
    private val name = "downloads-${NSUUID().UUIDString}"
    private val root = StoredDownloadFiles(NSTemporaryDirectory().trimEnd('/'))
    private val files = StoredDownloadFiles("${NSTemporaryDirectory().trimEnd('/')}/$name")

    @AfterTest
    fun cleanUp() = root.delete(name)

    @Test
    fun filesHaveTheNameOfTheirType() {
        fun extensionOf(text: String) = findFileExtension(byteArrayOf(0, 0, 0, -1) + text.encodeToByteArray())
        assertEquals("mp4", extensionOf("ftypisom"))
        assertEquals("mov", extensionOf("ftypqt  "))
        assertEquals("mov", extensionOf("moov...."))
        assertEquals("mov", findFileExtension(ByteArray(0)))
    }

    @Test
    fun audioFilesHaveTheirOwnTypes() {
        fun extensionOf(text: String) = findFileExtension(text.encodeToByteArray())
        assertEquals("mp4", findFileExtension(byteArrayOf(0, 0, 0, 28) + "ftypM4B ".encodeToByteArray()))
        assertEquals("mp3", extensionOf("ID3\u0004\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000"))
        assertEquals("mp3", findFileExtension(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64)))
        assertEquals("flac", extensionOf("fLaC\u0000\u0000\u0000\u0022"))
        assertEquals("wav", extensionOf("RIFF\u0000\u0000\u0000\u0000WAVE"))
        assertEquals("aiff", extensionOf("FORM\u0000\u0000\u0000\u0000AIFF"))
    }

    @Test
    fun answersOfTheServerHaveAReason() {
        assertEquals(Failed.Reason.MISSING, findFailure(404))
        assertEquals(Failed.Reason.REPLACED, findFailure(409))
        assertEquals(Failed.Reason.OTHER, findFailure(401))
        assertEquals(Failed.Reason.OTHER, findFailure(null))
    }

    @Test
    fun onlyAFullDiskIsALackOfSpace() {
        fun error(
            domain: String?,
            code: Long,
            underlying: NSError? = null,
        ) = NSError(domain, code, underlying?.let { mapOf<Any?, Any?>(NSUnderlyingErrorKey to it) })
        val full = error(NSPOSIXErrorDomain, 28)
        assertTrue(full.isNoSpace())
        assertTrue(error(NSCocoaErrorDomain, NSFileWriteOutOfSpaceError).isNoSpace())
        assertTrue(error(NSCocoaErrorDomain, NSFileWriteUnknownError, full).isNoSpace())
        assertFalse(error(NSCocoaErrorDomain, NSFileWriteNoPermissionError).isNoSpace())
        assertFalse(error(NSCocoaErrorDomain, NSFileNoSuchFileError).isNoSpace())
    }

    @Test
    fun storesWhatBelongsToADownload() {
        assertNull(files.read("user/link/record.json"))
        assertEquals(emptyList(), files.list("user"))
        files.write("user/link/record.json", "first ä")
        files.write("user/link/record.json", "second ä")
        files.write("user/progress.json", "{}")
        assertEquals("second ä", files.read("user/link/record.json"))
        assertEquals(setOf("link", "progress.json"), files.list("user").toSet())
        assertNull(files.read("user/progress.json/record.json"))
        val picture = byteArrayOf(-1, 0, 1)
        files.write("user/link/previews.bif", picture)
        assertContentEquals(picture, files.readBytes("user/link/previews.bif"))
        assertNull(files.readBytes("user/link/other"))
        assertTrue(files.urlOf("user/a b").run { startsWith("file:///") && endsWith("/user/a%20b") })
        files.delete("user/link")
        assertEquals(listOf("progress.json"), files.list("user"))
        files.delete("user/link")
    }
}
