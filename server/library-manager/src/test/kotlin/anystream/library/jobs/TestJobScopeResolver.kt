package anystream.library.jobs

import anystream.models.DirectoryId
import anystream.models.LibraryId

/**
 * Returns a fixed [JobScope] for tests that don't exercise scope-aware
 * routing. The CommandCoordinator's per-target dao lookups are wired around
 * by passing a resolver that always succeeds.
 */
fun stubJobScopeResolver(
    scope: JobScope = JobScope(LibraryId("test-library"), DirectoryId("test-directory")),
): JobScopeResolver = JobScopeResolver { scope }
