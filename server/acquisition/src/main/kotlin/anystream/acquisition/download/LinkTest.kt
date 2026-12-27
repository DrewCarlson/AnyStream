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
package anystream.acquisition.download

import anystream.models.FileTransfer
import anystream.util.createTemporaryName
import anystream.util.ignoreFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.UserPrincipal
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.getOwner
import kotlin.io.path.isDirectory

private const val NOT_WRITABLE = "The server can't write to this folder."
private const val NOT_SUPPORTED = "The disk doesn't support hard links."

class LinkTestResult(
    /** Null when it can't be told yet, or when nothing can be written there. */
    val transfer: FileTransfer?,
    /** Why files can't be linked. */
    val problem: String? = null,
)

/**
 * Finds out whether files of a download folder can be linked into the libraries. Only a real link tells that, for example
 * two mounts of the same disk in a container refuse it.
 */
class LinkTest(
    private val createLink: (link: Path, file: Path) -> Unit = { link, file -> Files.createLink(link, file) },
) {
    /**
     * Tests each of the [libraryFolders], which should include the subfolders with a disk of their own.
     *
     * @param keepsFiles whether the client still needs its files, see [DownloadClientAbilities.seeds].
     */
    suspend fun testFolders(
        downloadFolder: Path,
        libraryFolders: List<Path>,
        keepsFiles: Boolean,
    ): List<LinkTestResult> =
        runInterruptible(Dispatchers.IO) {
            // The server often only has to read the folder. Then the first finished download has to be tested.
            val file = try {
                downloadFolder.resolve(createTemporaryName()).createFile()
            } catch (_: IOException) {
                null
            }
            try {
                libraryFolders.map { test(file, it, keepsFiles) }
            } finally {
                ignoreFailure { file?.deleteIfExists() }
            }
        }

    /** The same with a [file] of a finished download, which isn't changed. */
    suspend fun testFile(
        file: Path,
        libraryFolder: Path,
        keepsFiles: Boolean,
    ): LinkTestResult = runInterruptible(Dispatchers.IO) { test(file, libraryFolder, keepsFiles) }

    private fun test(
        file: Path?,
        folder: Path,
        keepsFiles: Boolean,
    ): LinkTestResult {
        if (!folder.isDirectory()) return LinkTestResult(null, "The folder is missing. Check that its disk is connected.")
        val present = folder.resolve(createTemporaryName())
        val server = try {
            present.createFile().findOwner()
        } catch (_: IOException) {
            return LinkTestResult(null, NOT_WRITABLE)
        } finally {
            ignoreFailure { present.deleteIfExists() }
        }
        if (!keepsFiles) return LinkTestResult(FileTransfer.MOVE)
        if (file == null) return LinkTestResult(null)
        val link = folder.resolve(createTemporaryName())
        return try {
            createLink(link, file)
            LinkTestResult(FileTransfer.LINK)
        } catch (e: IOException) {
            LinkTestResult(
                FileTransfer.COPY,
                describe(
                    e,
                    isOfAnother =
                        server != null && file.findOwner().let { it != null && it != server },
                ),
            )
        } catch (_: UnsupportedOperationException) {
            LinkTestResult(FileTransfer.COPY, NOT_SUPPORTED)
        } finally {
            ignoreFailure { link.deleteIfExists() }
        }
    }

    private fun Path.findOwner(): UserPrincipal? =
        try {
            getOwner(LinkOption.NOFOLLOW_LINKS)
        } catch (_: IOException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }

    private fun describe(
        error: IOException,
        isOfAnother: Boolean,
    ): String {
        val reason = (error as? FileSystemException)?.reason.orEmpty()
        return when {
            "cross-device" in reason.lowercase() -> {
                "The download folder is on another disk, or in another mount of the same one."
            }

            isOfAnother && (error is AccessDeniedException || "not permitted" in reason.lowercase()) -> {
                "The system doesn't allow links to files of another user."
            }

            error is AccessDeniedException -> {
                "The system doesn't allow links in this folder."
            }

            // What Linux says for disks like exFAT.
            reason.isEmpty() || "not permitted" in reason.lowercase() -> {
                NOT_SUPPORTED
            }

            else -> {
                reason
            }
        }
    }
}
