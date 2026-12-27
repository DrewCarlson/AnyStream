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
package anystream.service.acquisition

import anystream.acquisition.importing.LibraryImports
import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.models.DirectoryId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.minutes

private val INTERVAL = 1.minutes

/** Finds out again how downloads get into the libraries when a client or a folder of a library has changed. */
@SingleIn(ServerScope::class)
@Inject
class LibraryImportChecks(
    private val imports: LibraryImports,
    private val libraryDao: LibraryDao,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val requests = Channel<Unit>(Channel.CONFLATED)

    /** Returns at once, as a client may take long to answer. */
    fun request() {
        requests.trySend(Unit)
    }

    suspend fun run() {
        var checked: Map<DirectoryId, String>? = null
        while (true) {
            try {
                // Folders are added and removed in the background, so they are compared from time to time.
                val folders = libraryDao.fetchLibraryRootDirectories().associate { it.id to it.filePath }
                if (folders != checked) {
                    imports.check()
                    checked = folders
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Couldn't check how downloads get into the libraries", e)
            }
            if (withTimeoutOrNull(INTERVAL) { requests.receive() } != null) checked = null
        }
    }
}
