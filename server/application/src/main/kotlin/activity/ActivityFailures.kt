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
package anystream.activity

import anystream.db.BackgroundFailureDao
import anystream.di.ServerScope
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreviewScheduler
import anystream.jobs.fileNameOf
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityKind
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** The files of which previews, intros and credits or the loudness couldn't be prepared. */
@SingleIn(ServerScope::class)
@Inject
class ActivityFailures(
    private val dao: BackgroundFailureDao,
    private val previews: PreviewScheduler,
    private val markers: MarkerScheduler,
    private val loudness: LoudnessScheduler,
) {
    /** The newest first, none for other kinds of work. */
    suspend fun list(kind: ActivityKind): List<ActivityFailure> =
        dao.find(kind).map { failure ->
            ActivityFailure(
                mediaLinkId = failure.mediaLinkId,
                kind = kind,
                fileName = fileNameOf(failure.filePath),
                libraryName = failure.libraryName,
                message = failure.message,
                failedAt = failure.failedAt,
            )
        }

    /** Tries all of them once more. Those that fail again come back. */
    suspend fun retry(kind: ActivityKind) {
        val ids = dao.findIds(kind)
        if (ids.isEmpty()) return
        dao.delete(kind, ids)
        when (kind) {
            ActivityKind.PREVIEWS -> previews.retry(ids)
            ActivityKind.MARKERS -> markers.retry(ids)
            ActivityKind.LOUDNESS -> loudness.retry(ids)
            else -> Unit
        }
    }
}
