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
package anystream.books

import anystream.audiobook.AudiobookLibrary
import anystream.db.AudiobookFileDao
import anystream.db.BookFileDao
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.slf4j.LoggerFactory
import kotlin.time.measureTime

/**
 * Reads the files of books again that an older version of the server has read, as it didn't know everything that is in them.
 * Each file remembers that it was read, so this goes on where it was after a restart.
 */
@SingleIn(ServerScope::class)
@Inject
class BookTagsUpdate(
    private val bookFiles: BookFileDao,
    private val audiobookFiles: AudiobookFileDao,
    private val mediaLinkDao: MediaLinkDao,
    private val books: BookLibrary,
    private val audiobooks: AudiobookLibrary,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun run() {
        try {
            reread(bookFiles.findOutdated(), books::reread)
            reread(audiobookFiles.findOutdated(), audiobooks::reread)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("Couldn't read the files of books again", e)
        }
    }

    private suspend fun reread(
        files: List<MediaLinkId>,
        read: suspend (MediaLink) -> Unit,
    ) {
        if (files.isNotEmpty()) logger.info("Reading {} files of books again", files.size)
        for (id in files) {
            val time = measureTime {
                try {
                    mediaLinkDao.findById(id)?.let { read(it) }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    logger.warn("Couldn't read {} again", id, e)
                }
            }
            // Nobody waits for this, so half of the time is left to others.
            delay(time)
        }
    }
}
