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
package anystream.library.jobs

import anystream.commands.JobId
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.Stage

/**
 * Builds a [NewJobRow] with default scope values for tests that don't
 * exercise the (library, directory) routing introduced in V4.
 */
fun testNewJobRow(
    stage: Stage,
    targetKind: TargetKind,
    targetId: String,
    targetPath: String,
    nextAttemptAt: Long,
    libraryId: LibraryId = LibraryId("test-library"),
    directoryId: DirectoryId = DirectoryId("test-directory"),
    payload: String? = null,
    parentJobId: JobId? = null,
    rootJobId: JobId? = null,
    priority: Int = DEFAULT_JOB_PRIORITY,
    maxAttempts: Int = 5,
): NewJobRow =
    NewJobRow(
        stage = stage,
        targetKind = targetKind,
        targetId = targetId,
        targetPath = targetPath,
        libraryId = libraryId,
        directoryId = directoryId,
        payload = payload,
        parentJobId = parentJobId,
        rootJobId = rootJobId,
        priority = priority,
        maxAttempts = maxAttempts,
        nextAttemptAt = nextAttemptAt,
    )
