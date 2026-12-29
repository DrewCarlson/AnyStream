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
package anystream.service.tasks

import anystream.books.BookAuthorImages
import anystream.books.ConvertedBooks
import anystream.books.PdfPages
import anystream.db.MediaLinkDao
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.di.ServerScope
import anystream.jobs.PreviewStore
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.PersonImageStore
import anystream.models.api.BackupReason
import anystream.service.backup.DatabaseBackups
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.util.RemovedFiles
import anystream.util.TooManyUnusedFilesException
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import org.jooq.Table
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.InvalidPathException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

/** Younger files can belong to something that isn't in the database yet. */
private val MIN_AGE = 1.days

/** The names of files don't tell which subtitles they were made of. */
private val MIN_SUBTITLE_AGE = 30.days

/** Books are converted again when they are opened. */
private val MIN_BOOK_AGE = 30.days

/** Somebody who restored the wrong backup needs the files again. */
private val WAIT_AFTER_RESTORE = 7.days

/**
 * Deletes files that the server made for something that isn't in the database anymore.
 *
 * Covers of podcasts, downloaded subtitles and converted videos are deleted by what creates them.
 */
@SingleIn(ServerScope::class)
@Inject
class UnusedFiles(
    private val images: MetadataImageStore,
    private val personImages: PersonImageStore,
    private val authorImages: BookAuthorImages,
    private val books: ConvertedBooks,
    private val pdfPages: PdfPages,
    private val previews: PreviewStore,
    private val subtitles: SubtitleExtractor,
    private val mediaLinkDao: MediaLinkDao,
    private val backups: DatabaseBackups,
    private val db: DSLContext,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * @param isRequested by a user, who can know that most files are unused.
     * @param onRemoved is called with the number of files after each kind of them, as another one can fail.
     * @throws IllegalStateException when something wasn't cleaned up, after trying the rest.
     */
    suspend fun remove(
        isRequested: Boolean,
        onRemoved: (Int) -> Unit = {},
    ) {
        if (!hasAny(METADATA) || !hasAny(MEDIA_LINK)) return logger.info("Unused files stay, because the database is empty")
        if (!isRequested && wasJustRestored()) return logger.info("Unused files stay, because a backup was restored")
        val olderThan = Clock.System.now() - MIN_AGE
        val problems = listOfNotNull(
            remove("title artwork", onRemoved) { images.removeUnused(olderThan, isRequested) },
            remove("images of people", onRemoved) { personImages.removeUnused(olderThan, isRequested) },
            remove("images of authors", onRemoved) { authorImages.removeUnused(olderThan, isRequested) },
            remove("converted books", onRemoved) { books.removeUnused(Clock.System.now() - MIN_BOOK_AGE) },
            remove("pages of PDF files", onRemoved) {
                pdfPages.removeUnused(Clock.System.now() - MIN_BOOK_AGE) { ids -> mediaLinkDao.findByIds(ids).map { it.id }.toSet() }
            },
            remove("preview thumbnails", onRemoved) {
                previews.removeUnused(olderThan, isRequested) { ids -> mediaLinkDao.findByIds(ids).map { it.id }.toSet() }
            },
            remove("extracted subtitles", onRemoved) {
                val files = mediaLinkDao.findKnownFilePaths().mapNotNull { path ->
                    try {
                        fs.getPath(path)
                    } catch (_: InvalidPathException) {
                        null
                    }
                }
                subtitles.removeUnused(files, Clock.System.now() - MIN_SUBTITLE_AGE, isRequested)
            },
        )
        check(problems.isEmpty()) { problems.joinToString(" ") }
    }

    /** Returns what went wrong. */
    private suspend fun remove(
        name: String,
        onRemoved: (Int) -> Unit,
        block: suspend () -> RemovedFiles,
    ): String? =
        try {
            val removed = withContext(IO) { block() }
            if (removed.count > 0) logger.info("Deleted unused {}: {} files with {} bytes", name, removed.count, removed.bytes)
            onRemoved(removed.count)
            null
        } catch (e: TooManyUnusedFilesException) {
            "${e.unused} of ${e.total} files with $name are unused. If that's expected, start this task to delete them."
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.error("Failed to delete unused {}", name, e)
            "Couldn't delete unused $name."
        }

    private suspend fun hasAny(table: Table<*>): Boolean =
        db
            .selectOne()
            .from(table)
            .limit(1)
            .fetchAsync()
            .await()
            .size > 0

    /** The server saves the database before it is replaced. */
    private suspend fun wasJustRestored(): Boolean {
        val time = Clock.System.now() - WAIT_AFTER_RESTORE
        return backups.get().backups.any { it.reason == BackupReason.BEFORE_RESTORE && it.createdAt > time }
    }
}
