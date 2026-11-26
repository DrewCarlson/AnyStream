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

import anystream.models.DirectoryId
import anystream.models.LibraryId

/**
 * Returns a fixed [JobScope] for tests that don't exercise scope-aware
 * routing. The CommandCoordinator's per-target dao lookups are wired around
 * by passing a resolver that always succeeds.
 */
fun stubJobScopeResolver(scope: JobScope = JobScope(LibraryId("test-library"), DirectoryId("test-directory"))): JobScopeResolver =
    JobScopeResolver { scope }
