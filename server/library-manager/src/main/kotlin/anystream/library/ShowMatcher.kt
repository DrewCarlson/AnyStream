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
package anystream.library

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobPayload
import anystream.library.jobs.encode
import anystream.library.jobs.identifyAgain
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.api.ProblemGroupResult
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Lets those who manage the collection say that all files of a show are another one. */
@SingleIn(ServerScope::class)
@Inject
class ShowMatcher(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val jobDao: JobDao,
) {
    /**
     * Matches all files of the [show] with the show [remoteId], wherever they are. Their names tell their episodes, also when
     * a user chose them before. The same show does that again.
     */
    suspend fun match(
        show: Metadata,
        remoteId: RemoteId,
        userId: UserId?,
    ): ProblemGroupResult {
        val files = mediaLinkDao.findFilesOfShow(show.id)
        // The first files can be matched before the last ones are queued.
        mediaLinkDao.keepWatched(files.map { it.id }, isSameShow = show.remoteId == remoteId.canonical)
        val payloads = files.associateWith { JobPayload.ManualMatch(remoteId, isExtra = it.extraType != null).encode() }
        val skipped = jobDao.identifyAgain(payloads, libraryDao.fetchLibraryRootDirectories(), userId)
        return ProblemGroupResult(files = files.size - skipped.size, skipped = skipped.size)
    }

    /** Whether files of the show [showId] are still being matched. */
    suspend fun isMatching(showId: MetadataId): Boolean = jobDao.isMatchingAgain(showId, System.currentTimeMillis())
}
