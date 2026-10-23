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
