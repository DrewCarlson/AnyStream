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
package anystream.client.downloads

import anystream.models.ClientCapabilities
import anystream.models.UserId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Small files that belong to downloads. They must not be part of backups, and are only called in the background. */
interface DownloadFiles {
    /** The names of what [directory] contains, empty when it doesn't exist. */
    fun list(directory: String): List<String>

    /** Null when there is none. */
    fun read(path: String): String?

    /** Null when there is none. */
    fun readBytes(path: String): ByteArray?

    /** Replaces the file as a whole, creating its directories. */
    fun write(
        path: String,
        text: String,
    ) = write(path, text.encodeToByteArray())

    /** Like for text. */
    fun write(
        path: String,
        bytes: ByteArray,
    )

    /** For everything that loads pictures, starts with `file://`. */
    fun urlOf(path: String): String

    /** With everything that it contains. */
    fun delete(path: String)
}

/** What the system does for a [DownloadKey]. */
data class TransferState(
    val status: DownloadStatus,
    val progress: Float = 0f,
    val receivedBytes: Long = 0,
)

/** Receives and keeps the media files, also while the app isn't used. */
interface DownloadTransfers {
    val capabilities: suspend () -> ClientCapabilities

    /** Of all users, null until it is known. */
    val states: StateFlow<Map<DownloadKey, TransferState>?>

    val allowsMobileData: Flow<Boolean>

    fun setAllowsMobileData(isAllowed: Boolean)

    /** Continues when it was started before, also after a failure. Only runs while its user is signed in. */
    fun start(key: DownloadKey)

    fun remove(key: DownloadKey)

    /** Whether the user allows more than small requests with the current connection. */
    fun canLoadPictures(): Boolean = true

    /** In bytes, what the system needs for itself is not included. */
    fun freeSpace(): Long

    /** Other users can't use what they download. Null when nobody is signed in. */
    fun setCurrentUser(userId: UserId?)

    /** Calls [Downloads.sync] once there is a connection, also when the app isn't used anymore. */
    fun requestSync()

    /** Calls [Downloads.sync] from time to time, on systems that allow it while the app isn't used. */
    fun setKeepsEpisodes(isKeeping: Boolean) = Unit

    /** What the player opens for [key]. */
    fun urlOf(key: DownloadKey): String
}
